// LGPL-2.1-or-later. Use the actual decoded layout, never compressed passthrough.
const fs = require('fs'), path = require('path');
function apply(root) {
  const dir = path.join(root, 'ijkmedia/ijkplayer');
  const header = path.join(dir, 'ff_ffplay_def.h'), source = path.join(dir, 'ff_ffplay.c');
  const insert = (text, anchor, replacement) => {
    if (text.includes(replacement)) return text;
    if (text.split(anchor).length !== 2) throw Error('Unexpected IJK anchor: ' + anchor);
    return text.replace(anchor, replacement);
  };
  const original = fs.readFileSync(header, 'utf8');
  const h = original.includes('    int ntv_karaoke;\n    int ntv_stereo_pcm;') ? original : insert(original, '} FFPlayer;',
    '    int ntv_karaoke;\n    int ntv_stereo_pcm;\n} FFPlayer;');
  let s = fs.readFileSync(source, 'utf8');
  const audio = '/* prepare a new audio buffer */';
  s = insert(s, audio, '#include "ntv_karaoke.h"\n' + audio);
  const advance = '        len -= len1;\n        stream += len1;\n        is->audio_buf_index += len1;';
  s = insert(s, advance, `        if (is->audio_buf) {
            int stereo = !is->ntv_audio_output && is->audio_src.channels == 2
                && is->audio_tgt.channels == 2 && is->audio_tgt.fmt == AV_SAMPLE_FMT_S16;
            __atomic_store_n(&ffp->ntv_stereo_pcm, stereo, __ATOMIC_RELAXED);
            if (stereo && __atomic_load_n(&ffp->ntv_karaoke, __ATOMIC_RELAXED))
                ntv_remove_center((int16_t *)stream, len1);
        }
${advance}`);
  const get = 'int64_t ffp_get_property_int64(FFPlayer *ffp, int id, int64_t default_value)\n{\n    switch (id) {';
  const set = 'void ffp_set_property_int64(FFPlayer *ffp, int id, int64_t value)\n{\n    switch (id) {';
  s = insert(s, get, get + `
        case 22018: /* 0 unavailable, 1 stereo PCM, 2 center suppressed */
            if (!ffp || !__atomic_load_n(&ffp->ntv_stereo_pcm, __ATOMIC_RELAXED)) return 0;
            return __atomic_load_n(&ffp->ntv_karaoke, __ATOMIC_RELAXED) ? 2 : 1;`);
  if (!s.includes('case 22018:\n            if (ffp) __atomic_store_n(&ffp->ntv_karaoke,')) s = insert(s, set, set + `
        case 22018:
            if (ffp) __atomic_store_n(&ffp->ntv_karaoke, value != 0, __ATOMIC_RELAXED);
            break;`);
  fs.copyFileSync(path.join(__dirname,'ntv_karaoke.h'),path.join(dir,'ntv_karaoke.h'));
  fs.writeFileSync(header,h);
  fs.writeFileSync(source,s);
}
module.exports = apply;
if (require.main === module) apply(path.resolve(process.argv[2] || '.codex-tmp/ijkplayer-0.8.8'));
