#ifndef QUEST_SECURE_ZERO_H
#define QUEST_SECURE_ZERO_H
#include <stddef.h>
/* Volatile stores must not be removed as dead stores by C/C++ compilers.
 * Portable across Android Bionic and host glibc. */
static inline void quest_secure_zero(void *ptr, size_t len) {
    volatile unsigned char *p = (volatile unsigned char *)ptr;
    while (len != 0) {
        *p++ = 0;
        --len;
    }
}
#endif
