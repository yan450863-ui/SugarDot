#include <errno.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/prctl.h>
#include <unistd.h>

int main(int argc, char **argv) {
    if (argc < 3) {
        fputs("Expected parent pid and PRoot command\n", stderr);
        return 2;
    }
    char *parent_end;
    long expected_parent = strtol(argv[1], &parent_end, 10);
    if (*parent_end != '\0' || expected_parent <= 1) {
        fputs("Invalid engine parent pid\n", stderr);
        return 2;
    }
    if (prctl(PR_SET_PDEATHSIG, SIGQUIT) != 0) {
        perror("prctl(PR_SET_PDEATHSIG)");
        return 1;
    }
    if (getppid() != expected_parent) return 1;
    printf("%ld\n", (long) getpid());
    fflush(stdout);
    execv(argv[2], argv + 2);
    int exec_error = errno;
    perror("execv(PRoot)");
    return exec_error == ENOENT ? 127 : 126;
}
