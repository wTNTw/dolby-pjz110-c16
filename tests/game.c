// Silent OpenSL ES probe. Default 5.1.2, optional named layouts.
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <stdatomic.h>
#define CHECK(expr) do { SLresult r=(expr); if(r){fprintf(stderr,"%s: %u\n",#expr,r); return 1;} }while(0)
static float zeros[480*12];
static atomic_uint completed, errors;
static unsigned bytes;
static void refill(SLAndroidSimpleBufferQueueItf q,void *ctx) {
    atomic_fetch_add(&completed,1);
    if ((*q)->Enqueue(q,zeros,bytes)) atomic_fetch_add(&errors,1);
}
int main(int argc,char **argv){
    unsigned mask=0xc003f;
    if(argc>1){
        if(!strcmp(argv[1],"stereo")) mask=3;
        else if(!strcmp(argv[1],"5.1")) mask=0x3f;
        else if(!strcmp(argv[1],"7.1")) mask=0x63f;
        else if(!strcmp(argv[1],"5.1.4")) mask=0x2d03f;
        else if(!strcmp(argv[1],"7.1.4")) mask=0x2d63f;
        else if(strcmp(argv[1],"5.1.2")) return 2;
    }
    unsigned ch=__builtin_popcount(mask);
    bytes=480*ch*sizeof(float);
    SLObjectItf engine,mix,player;
    SLEngineItf e;
    CHECK(slCreateEngine(&engine,0,NULL,0,NULL,NULL));
    CHECK((*engine)->Realize(engine,SL_BOOLEAN_FALSE));
    CHECK((*engine)->GetInterface(engine,SL_IID_ENGINE,&e));
    CHECK((*e)->CreateOutputMix(e,&mix,0,NULL,NULL));
    CHECK((*mix)->Realize(mix,SL_BOOLEAN_FALSE));
    SLDataLocator_AndroidSimpleBufferQueue buf={SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE,4};
    SLAndroidDataFormat_PCM_EX fmt={SL_ANDROID_DATAFORMAT_PCM_EX,ch,48000000,32,32,mask,SL_BYTEORDER_LITTLEENDIAN,SL_ANDROID_PCM_REPRESENTATION_FLOAT};
    SLDataSource source={&buf,&fmt};
    SLDataLocator_OutputMix out={SL_DATALOCATOR_OUTPUTMIX,mix};
    SLDataSink sink={&out,NULL};
    SLInterfaceID ids[]={SL_IID_ANDROIDSIMPLEBUFFERQUEUE};
    SLboolean req[]={SL_BOOLEAN_TRUE};
    CHECK((*e)->CreateAudioPlayer(e,&player,&source,&sink,1,ids,req));
    CHECK((*player)->Realize(player,SL_BOOLEAN_FALSE));
    SLAndroidSimpleBufferQueueItf q;
    SLPlayItf play;
    CHECK((*player)->GetInterface(player,SL_IID_ANDROIDSIMPLEBUFFERQUEUE,&q));
    CHECK((*player)->GetInterface(player,SL_IID_PLAY,&play));
    CHECK((*q)->RegisterCallback(q,refill,NULL));
    for(int i=0;i<4;i++) CHECK((*q)->Enqueue(q,zeros,bytes));
    CHECK((*play)->SetPlayState(play,SL_PLAYSTATE_PLAYING));
    sleep(6);
    CHECK((*play)->SetPlayState(play,SL_PLAYSTATE_STOPPED));
    (*player)->Destroy(player);
    (*mix)->Destroy(mix);
    (*engine)->Destroy(engine);
    printf("channels=%u frames=%u enqueue_errors=%u\n",ch,completed*480,errors);
    return errors || completed<450;
}
