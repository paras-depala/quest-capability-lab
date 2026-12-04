/* Host-native smoke test with dummy inputs; never log derived keys. */
#include <stdint.h>
#include <string.h>
#include <stdio.h>
#include <spake2/spake2.h>
#include "quest-secure-zero.h"
static int trial(int same) {
    static const uint8_t alice_name[] = "adb pair client";
    static const uint8_t bob_name[] = "adb pair server";
    uint8_t a_password[70] = {0}, b_password[70] = {0};
    memcpy(a_password, "123456", 6);
    memcpy(b_password, same ? "123456" : "654321", 6);
    for (int i = 6; i < 70; ++i) a_password[i] = b_password[i] = (uint8_t)i;
    struct spake2_ctx_st *a=SPAKE2_CTX_new(spake2_role_alice,alice_name,sizeof(alice_name),bob_name,sizeof(bob_name));
    struct spake2_ctx_st *b=SPAKE2_CTX_new(spake2_role_bob,bob_name,sizeof(bob_name),alice_name,sizeof(alice_name));
    uint8_t am[32],bm[32],ak[64],bk[64];
    size_t an=0,bn=0,akn=0,bkn=0;
    int ok=a&&b&&SPAKE2_generate_msg(a,am,&an,sizeof(am),a_password,sizeof(a_password))==1
        &&SPAKE2_generate_msg(b,bm,&bn,sizeof(bm),b_password,sizeof(b_password))==1
        &&an==32&&bn==32
        &&SPAKE2_process_msg(a,ak,&akn,sizeof(ak),bm,bn)==1
        &&SPAKE2_process_msg(b,bk,&bkn,sizeof(bk),am,an)==1
        &&akn==64&&bkn==64&&((memcmp(ak,bk,64)==0)==same);
    SPAKE2_CTX_free(a); SPAKE2_CTX_free(b);
    quest_secure_zero(ak,sizeof(ak)); quest_secure_zero(bk,sizeof(bk));
    return ok;
}
int main(void){
    unsigned char cleared[64];
    memset(cleared,0xA5,sizeof(cleared));
    quest_secure_zero(cleared,sizeof(cleared));
    for(size_t i=0;i<sizeof(cleared);++i) if(cleared[i]!=0){fputs("Secure clearing failed\n",stderr);return 1;}
    for(int i=0;i<8;++i) if(!trial(1)||!trial(0)){fputs("Native SPAKE2 agreement test failed\n",stderr);return 1;}
    puts("Native SPAKE2 agreement and mismatched-password tests passed.");
    return 0;
}
