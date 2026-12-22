/* LGPL-2.1-or-later. Subtract centered vocals after S16 gain/mute, before SDL. */
#ifndef NTV_KARAOKE_H
#define NTV_KARAOKE_H
#include <stdint.h>

static inline void ntv_remove_center(int16_t *pcm, int bytes)
{
    /* In-phase dual mono survives downmix on TVs with a single speaker. */
    for (int i = 0; i + 3 < bytes; i += 4, pcm += 2) {
        int side = ((int)pcm[0] - (int)pcm[1]) / 2;
        pcm[0] = pcm[1] = (int16_t)side;
    }
}
#endif
