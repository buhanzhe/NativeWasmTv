// Browser AEC does not normally know what the separate TV speaker played.
// Estimate the LAN + acoustic delay from our own transmitted PCM, not from a fixed delay.
(function (root) {
  "use strict";
  class VoiceFilter {
    constructor() {
      this.reference = new Float32Array(32768);
      this.low = new Float32Array(2048);
      this.mic = new Float32Array(2048);
      this.pos = this.blocks = this.lastX = this.lastY = this.delay = this.loss = 0;
      this.gate = 1;
      this.floor = 0.003;
    }
    // 3 kHz coarse search on the recent 40 ms, then refine in the original 48 kHz signal.
    estimate() {
      const end = this.pos >> 4;
      let best = 0, delay = 0, power = 0;
      for (let i = 0; i < 120; i++) power += this.mic[(end-1-i)&2047] ** 2;
      if (power < 0.0001) return 0;
      for (let lag = 120; lag <= 1260; lag++) {
        let xy = 0, yy = 0;
        for (let i = 0; i < 120; i += 2) {
          const b = this.low[(end-1-i-lag)&2047];
          xy += b * this.mic[(end-1-i)&2047];
          yy += b * b;
        }
        const score = xy*xy / (yy * power * 0.5 + 1e-12);
        if (score > best) { best = score; delay = lag * 16; }
      }
      return best > 0.31 ? delay : 0;
    }
    // Input is exactly one 10 ms packet. No extra look-ahead or output queue.
    process(block, echo, noise, volume) {
      const pos = this.pos;
      let power = 0, sum = 0;
      for (let i = 0; i < 480; i++) {
        const x = block[i];
        this.lastY = x - this.lastX + 0.991 * this.lastY;
        this.lastX = x;
        const y = noise ? this.lastY : x;
        block[i] = y;
        power += y*y;
        sum += y;
        if ((i & 15) === 15) { this.mic[((pos+i)>>4)&2047] = sum/16; sum = 0; }
      }
      const rms = Math.sqrt(power / 480);
      if (rms < this.floor * 2) this.floor += (rms - this.floor) * (rms < this.floor ? 0.12 : 0.007);
      this.floor = Math.min(0.009, Math.max(0.0015, this.floor));
      let gain = noise ? Math.min(1, Math.max(0.12, (rms / this.floor - 0.9) * 0.65)) : 1;
      if (!echo) this.delay = this.loss = 0;
      if (echo && ++this.blocks % 4 === 0) {
        const candidate = this.estimate();
        if (candidate) this.delay = candidate;
      }
      let factor = 0;
      if (echo && this.delay) {
        let best = 0, bestLag = this.delay;
        for (let lag = this.delay - 12; lag <= this.delay + 12; lag++) {
          let xy = 0, yy = 0;
          for (let i = 0; i < 480; i += 2) {
            const ref = this.reference[(pos+i-lag)&32767];
            xy += ref * block[i]; yy += ref * ref;
          }
          const score = xy*xy / (0.5 * power * yy + 1e-10);
          // Keep near-end singing and double-talk. Only subtract a strong coherent return.
          if (score > best && score > 0.42 && yy > 0.002 && Math.abs(xy) < 0.90 * yy) {
            best = score; bestLag = lag; factor = xy / yy;
          }
        }
        this.delay = bestLag;
        if (factor) this.loss = 0;
        else if (++this.loss > 6) this.delay = 0;
      }
      const step = gain > this.gate ? 0.016 : 0.001;
      for (let i = 0; i < 480; i++) {
        this.gate += (gain - this.gate) * step;
        const clean = (block[i] - factor * this.reference[(pos+i-this.delay)&32767]) * this.gate;
        block[i] = clean;
        const sent = Math.max(-1, Math.min(1, clean * volume));
        this.reference[(pos+i)&32767] = sent;
        sum += sent;
        if ((i & 15) === 15) { this.low[((pos+i)>>4)&2047] = sum/16; sum = 0; }
      }
      this.pos = (pos + 480) & 32767;
    }
  }

  // Some phones expose a stereo pair, others expose only the OS beamformed mono track.
  // Do not sum opposite-polarity channels or dilute a live mic with a dead one.
  function mix(left, right, output) {
    let a = 0, b = 0, cross = 0;
    for (let i = 0; i < left.length; i++) {
      a += left[i]*left[i]; b += right[i]*right[i]; cross += left[i]*right[i];
    }
    if (cross < 0 || Math.min(a,b) < Math.max(a,b) * 0.08) output.set(a >= b ? left : right);
    else for (let i = 0; i < left.length; i++) output[i] = (left[i]+right[i])*0.5;
    return output;
  }
  root.NtvVoiceFilter = VoiceFilter;
  root.ntvMixMics = mix;
})(typeof module === "object" ? module.exports : window);
