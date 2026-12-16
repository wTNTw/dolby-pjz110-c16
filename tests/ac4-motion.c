#include <stdio.h>
#include <assert.h>
#include <string.h>
#include "hook_ac4.c"
static int spatial;
int sys_prop_get(const char *key,char *v){
    v[0]=spatial && !strcmp(key,"debug.mio.dolby.ac4ims") ? '1':'0';
    v[1]=0;
    return 1;
}
int log_print(int p,const char *tag,const char *fmt,...){return 0;}
static struct render_ctx ctx;
static unsigned bit;
static uint8_t frame[16];
static void put(unsigned value,unsigned n){
    while(n--){
        frame[bit/8]|=((value>>n)&1)<<(7-bit%8);
        bit++;
    }
}
static void point(unsigned x,unsigned y,unsigned z,int silent,int ramp){
    memset(frame,0,sizeof frame);
    frame[1]=1; frame[3]=12; bit=32;
    put(0,2);put(0,5);put(1,1);put(0,1);put(0,1);put(1,4);
    put(1,4);put(8,4);put(0,1);
    put(0,12);
    if(ramp<3) put(ramp,2);
    else {put(3,2); put(1,1); put(ramp-3,4);}
    put(1,1);
    put(0,1);put(silent,2);
    if(silent==2) put(0,6); // maximum declared object gain
    put(1,1);
    put(x,6);put(y,6);put(1,1);put(z,4);put(0,4);put(1,1);put(0,5);
    assert(bit<=8*sizeof frame);
    render_714_frame(&ctx,2048,frame,sizeof frame);
}
static void reset(void){
    memset(&ctx,0,sizeof ctx);
    for(int i=0;i<2048;i++)ctx.obj_pcm[i*MAX_OBJ]=8192;
}
int main(void){
    for(int silent=0;silent<=1;silent++){
        reset();
        point(0,0,0,silent,0);
        assert(ctx.has_obj && ctx.out_ch==12);
        assert(ctx.out_pcm[0]==(silent?0:8192));
        point(62,62,15,0,1);
        assert(ctx.out_ch==12);
        for(int i=1;i<512;i++){
            assert(ctx.out_pcm[i*12]<=ctx.out_pcm[(i-1)*12]);
            assert(ctx.out_pcm[i*12+11]>=ctx.out_pcm[(i-1)*12+11]);
        }
        assert(ctx.out_pcm[511*12+11]==8192 && ctx.out_pcm[511*12]==0);
    }
    const unsigned positions[][4]={{0,0,0,0},{62,0,0,1},{31,0,0,2},
        {0,62,0,4},{62,62,0,5},{0,31,0,6},{62,31,0,7},
        {0,0,15,8},{62,0,15,9},{0,62,15,10},{62,62,15,11}};
    for(unsigned j=0;j<sizeof positions/sizeof *positions;j++){
        const unsigned *v=positions[j];
        reset();
        point(v[0],v[1],v[2],0,0);
        assert(ctx.out_ch==12);
        for(unsigned k=0;k<12;k++)assert(ctx.out_pcm[k]==(v[3]==k?8192:0));
    }
    // At a non-power-of-two duration truncation used to leave energy on
    // the old channel. Compare each sample against the exact linear ramp.
    int worst=0, missed=0;
    for(int code=0;code<16;code++){
        int n=ramp_ext[code];
        reset();
        point(0,0,0,0,0);
        point(62,62,15,0,3+code);
        for(int i=1;i<=n;i++){
            int a=ctx.out_pcm[(i-1)*12], b=ctx.out_pcm[(i-1)*12+11];
            int residual=a-(8192*(n-i)+n/2)/n;
            if(residual<0)residual=-residual;
            if(residual>worst)worst=residual;
            residual=b-(8192*i+n/2)/n;
            if(residual<0)residual=-residual;
            if(residual>worst)worst=residual;
            if(i==n && (a || b!=8192))missed++;
        }
    }
    printf("Ramp peak error %d PCM units, missed endpoints %d/16\n",worst,missed);
    fflush(stdout);
    assert(!missed && worst<=1);
    // Maximum gain at either end must not overflow the per-pair accumulator.
    reset();
    point(0,0,0,2,0);
    point(62,62,15,2,3+14);
    assert(ctx.out_pcm[0]>29000 && ctx.out_pcm[2001*12+11]>29000);
    assert(ctx.out_pcm[2001*12]==0);
    // L/R bed metadata from the reference renderer's IMS test.
    const uint8_t ims[]={0,2,0,12,2,17,0,68,38,0,15,241,8,96,32,0};
    for(spatial=0;spatial<=1;spatial++){
        reset();
        render_714_frame(&ctx,1024,ims,sizeof ims);
        assert(ctx.prev_oc==2 && ctx.prev_bed[0]==0 && ctx.prev_bed[1]==1);
        assert(!ctx.has_obj && ctx.out_ch==(spatial?12:2));
    }
    puts("AC-4 motion, muted onset, 11 speaker positions and IMS bed passed");
}
