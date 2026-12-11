#include <errno.h>
#include <signal.h>
#include <stdio.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <unistd.h>

static void stop_server(int signal_number) {
    // Exiting the supervisor makes the kernel kill its server child.
    // This avoids the upstream server's failing SIGTERM cleanup path.
    _exit(0);
}

int main(int argc, char **argv) {
    if (argc < 2) return 2;
    // The server must also exit when Android kills its owning application process.
    if (prctl(PR_SET_PDEATHSIG, SIGKILL) != 0 || getppid() == 1) return 3;
    struct sigaction action = {0};
    action.sa_handler = stop_server;
    sigemptyset(&action.sa_mask);
    if (sigaction(SIGTERM, &action, NULL) != 0 || sigaction(SIGINT, &action, NULL) != 0) return 4;

    pid_t supervisor = getpid();
    pid_t server = fork();
    if (server < 0) return 5;
    if (server == 0) {
        if (prctl(PR_SET_PDEATHSIG, SIGKILL) != 0 || getppid() != supervisor) return 3;
        signal(SIGTERM, SIG_DFL);
        signal(SIGINT, SIG_DFL);
        execv(argv[1], argv + 1);
        perror("local model launcher");
        return 6;
    }

    int status;
    while (waitpid(server, &status, 0) < 0) {
        if (errno != EINTR) return 7;
    }
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}
