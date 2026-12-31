#ifndef PLAYFAIR_H
#define PLAYFAIR_H

/* Returns 0 on success, -1 when the key message is malformed (e.g. invalid mode byte). */
int playfair_decrypt(unsigned char* message3, unsigned char* cipherText, unsigned char* keyOut);

#endif
