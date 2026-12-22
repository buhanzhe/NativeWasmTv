// No audio is sent to this node's output. Batch 10 ms per message off the UI thread.
class NtvCapture extends AudioWorkletProcessor {
  constructor() {
    super();
    this.block = new Float32Array(Math.round(sampleRate / 100));
    this.pos = 0;
  }
  process(inputs) {
    const input = inputs[0][0];
    if (input) for (let i = 0; i < input.length; i++) {
      this.block[this.pos++] = input[i];
      if (this.pos === this.block.length) {
        this.port.postMessage({samples: this.block, at: currentTime});
        this.pos = 0;
      }
    }
    return true;
  }
}
registerProcessor("ntv-capture", NtvCapture);
