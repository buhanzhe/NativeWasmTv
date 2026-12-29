// No audio is sent to this node's output. Batch 10 ms per message off the UI thread.
class NtvCapture extends AudioWorkletProcessor {
  constructor() {
    super();
    this.block = new Float32Array(Math.round(sampleRate / 100));
    this.second = new Float32Array(this.block.length);
    this.pos = 0;
  }
  process(inputs) {
    const input = inputs[0][0];
    const right = inputs[0][1];
    if (input) for (let i = 0; i < input.length; i++) {
      if (right) this.second[this.pos] = right[i];
      this.block[this.pos++] = input[i];
      if (this.pos === this.block.length) {
        this.port.postMessage({samples: this.block, right: right ? this.second : null, at: currentTime});
        this.pos = 0;
      }
    }
    return true;
  }
}
registerProcessor("ntv-capture", NtvCapture);
