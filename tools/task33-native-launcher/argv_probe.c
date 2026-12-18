#include <stdio.h>
#include <string.h>

/* Throwaway probe: serialize each argument including its NUL terminator. */
int main(int argc, char **argv) {
    for (int i = 1; i < argc; ++i) {
        size_t bytes = strlen(argv[i]) + 1;
        if (fwrite(argv[i], 1, bytes, stdout) != bytes) return 1;
    }
    return fflush(stdout) == EOF ? 1 : 0;
}
