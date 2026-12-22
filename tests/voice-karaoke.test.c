#include <assert.h>
#include "../tools/ijk/ntv_karaoke.h"

int main(void) {
    int16_t signal[] = {700,700, -200,-200, 32767,-32768, -32768,32767, 1200,800, 77};
    ntv_remove_center(signal, sizeof(signal));
    for(int i=0;i<4;i++) assert(signal[i]==0);
    assert(signal[4]==32767 && signal[5]==32767);
    assert(signal[6]==-32767 && signal[7]==-32767);
    assert(signal[8]==200 && signal[9]==200);
    assert(signal[10]==77);
    return 0;
}
