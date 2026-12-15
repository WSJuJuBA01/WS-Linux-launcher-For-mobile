
#define _GNU_SOURCE

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

static volatile sig_atomic_t stop_requested = 0;

static void on_stop(int signal_number) {
    (void) signal_number;
    stop_requested = 1;
}

static int write_all(int fd, const unsigned char *data, size_t length) {
    size_t offset = 0;

    while (offset < length) {
        ssize_t written = write(fd, data + offset, length - offset);

        if (written > 0) {
            offset += (size_t) written;
            continue;
        }

        if (written < 0 && errno == EINTR) continue;

        return -1;
    }

    return 0;
}

static int connect_control_socket(const char *name) {
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);

    if (fd < 0) return -1;

    struct sockaddr_un address;
    memset(&address, 0, sizeof(address));

    address.sun_family = AF_UNIX;

    size_t name_length = strlen(name);

    if (name_length + 1 >= sizeof(address.sun_path)) {
        close(fd);
        errno = ENAMETOOLONG;
        return -1;
    }

    address.sun_path[0] = '\0';

    memcpy(
        address.sun_path + 1,
        name,
        name_length
    );

    socklen_t address_length =
        (socklen_t) (
            offsetof(struct sockaddr_un, sun_path)
            + 1
            + name_length
        );

    for (int attempt = 0; attempt < 120; attempt++) {
        if (connect(
            fd,
            (struct sockaddr *) &address,
            address_length
        ) == 0) {
            return fd;
        }

        if (
            errno != ECONNREFUSED
            && errno != ENOENT
            && errno != EINTR
        ) {
            break;
        }

        struct timespec delay = {
            .tv_sec = 0,
            .tv_nsec = 100000000L
        };

        nanosleep(&delay, NULL);
    }

    int saved_errno = errno;

    close(fd);

    errno = saved_errno;

    return -1;
}

static void apply_resize(
    int master,
    pid_t child,
    const unsigned char message[5]
) {
    if (message[0] != 'W') return;

    unsigned int rows =
        (unsigned int) message[1]
        | ((unsigned int) message[2] << 8);

    unsigned int cols =
        (unsigned int) message[3]
        | ((unsigned int) message[4] << 8);

    if (
        rows < 5
        || rows > 120
        || cols < 10
        || cols > 250
    ) {
        return;
    }

    struct winsize size;
    memset(&size, 0, sizeof(size));

    size.ws_row = (unsigned short) rows;
    size.ws_col = (unsigned short) cols;

    if (ioctl(master, TIOCSWINSZ, &size) == 0) {
        (void) kill(child, SIGWINCH);
    }
}

int main(int argc, char **argv) {
    if (argc < 4) {
        fprintf(
            stderr,
            "Usage: pty-runner SOCKET_NAME COMMAND ARG...\n"
        );

        return 2;
    }

    struct sigaction action;
    memset(&action, 0, sizeof(action));

    action.sa_handler = on_stop;
    sigemptyset(&action.sa_mask);

    sigaction(SIGTERM, &action, NULL);
    sigaction(SIGINT, &action, NULL);

    signal(SIGPIPE, SIG_IGN);

    const char *pid_file_path = getenv("WS_PTY_PID_FILE");

    if (pid_file_path != NULL && pid_file_path[0] != '\0') {
        FILE *pid_file = fopen(pid_file_path, "w");

        if (pid_file != NULL) {
            fprintf(pid_file, "%ld\n", (long) getpid());
            fclose(pid_file);
        }
    }

    int master = posix_openpt(
        O_RDWR | O_NOCTTY | O_CLOEXEC
    );

    if (master < 0) {
        perror("posix_openpt");
        return 10;
    }

    if (grantpt(master) != 0 || unlockpt(master) != 0) {
        perror("grantpt/unlockpt");
        close(master);
        return 11;
    }

    char *slave_name = ptsname(master);

    if (slave_name == NULL) {
        perror("ptsname");
        close(master);
        return 12;
    }

    int slave = open(
        slave_name,
        O_RDWR | O_NOCTTY | O_CLOEXEC
    );

    if (slave < 0) {
        perror("open pty slave");
        close(master);
        return 13;
    }

    struct winsize initial_size;
    memset(&initial_size, 0, sizeof(initial_size));

    initial_size.ws_row = 32;
    initial_size.ws_col = 96;

    (void) ioctl(
        slave,
        TIOCSWINSZ,
        &initial_size
    );

    pid_t child = fork();

    if (child < 0) {
        perror("fork");
        close(slave);
        close(master);
        return 14;
    }

    if (child == 0) {
        close(master);

        (void) setsid();

        if (ioctl(slave, TIOCSCTTY, 0) != 0) {
            perror("TIOCSCTTY");
            _exit(125);
        }

        (void) tcsetpgrp(slave, getpid());

        if (
            dup2(slave, STDIN_FILENO) < 0
            || dup2(slave, STDOUT_FILENO) < 0
            || dup2(slave, STDERR_FILENO) < 0
        ) {
            perror("dup2");
            _exit(126);
        }

        if (slave > STDERR_FILENO) close(slave);

        (void) unsetenv("WS_PTY_PID_FILE");

        (void) setenv(
            "TERM",
            "xterm-256color",
            1
        );

        (void) setenv(
            "COLORTERM",
            "truecolor",
            1
        );

        execvp(argv[2], &argv[2]);

        perror("execvp");
        _exit(127);
    }

    close(slave);

    int control = connect_control_socket(argv[1]);

    if (control < 0) {
        perror("connect control socket");

        (void) kill(child, SIGHUP);
        (void) waitpid(child, NULL, 0);

        close(master);

        return 15;
    }

    unsigned char input_buffer[8192];
    unsigned char output_buffer[8192];
    unsigned char control_buffer[5];

    size_t control_used = 0;

    int stdin_open = 1;
    int child_status = 0;
    int child_finished = 0;

    while (!stop_requested) {
        struct pollfd descriptors[3];
        nfds_t count = 0;

        int master_index = (int) count;

        descriptors[count].fd = master;
        descriptors[count].events =
            POLLIN | POLLERR | POLLHUP;
        descriptors[count].revents = 0;

        count++;

        int stdin_index = -1;

        if (stdin_open) {
            stdin_index = (int) count;

            descriptors[count].fd = STDIN_FILENO;
            descriptors[count].events =
                POLLIN | POLLERR | POLLHUP;
            descriptors[count].revents = 0;

            count++;
        }

        int control_index = (int) count;

        descriptors[count].fd = control;
        descriptors[count].events =
            POLLIN | POLLERR | POLLHUP;
        descriptors[count].revents = 0;

        count++;

        int poll_result = poll(
            descriptors,
            count,
            400
        );

        if (poll_result < 0 && errno != EINTR) {
            perror("poll");
            break;
        }

        if (poll_result > 0) {
            if (descriptors[master_index].revents & POLLIN) {
                ssize_t received = read(
                    master,
                    output_buffer,
                    sizeof(output_buffer)
                );

                if (received > 0) {
                    if (write_all(
                        STDOUT_FILENO,
                        output_buffer,
                        (size_t) received
                    ) != 0) {
                        break;
                    }

                } else if (
                    received < 0
                    && errno != EINTR
                    && errno != EAGAIN
                    && errno != EWOULDBLOCK
                ) {
                    if (errno == EIO) break;
                }
            }

            if (
                stdin_index >= 0
                && (
                    descriptors[stdin_index].revents
                    & (POLLIN | POLLHUP)
                )
            ) {
                ssize_t received = read(
                    STDIN_FILENO,
                    input_buffer,
                    sizeof(input_buffer)
                );

                if (received > 0) {
                    if (write_all(
                        master,
                        input_buffer,
                        (size_t) received
                    ) != 0) {
                        stdin_open = 0;
                    }

                } else if (received == 0) {
                    stdin_open = 0;

                } else if (
                    errno != EINTR
                    && errno != EAGAIN
                    && errno != EWOULDBLOCK
                ) {
                    stdin_open = 0;
                }
            }

            if (
                descriptors[control_index].revents & POLLIN
            ) {
                unsigned char chunk[64];

                ssize_t received = read(
                    control,
                    chunk,
                    sizeof(chunk)
                );

                if (received <= 0) {
                    if (
                        received == 0
                        || (errno != EINTR && errno != EAGAIN)
                    ) {
                        break;
                    }

                } else {
                    for (ssize_t i = 0; i < received; i++) {
                        control_buffer[control_used++] =
                            chunk[i];

                        if (control_used == sizeof(control_buffer)) {
                            apply_resize(
                                master,
                                child,
                                control_buffer
                            );

                            control_used = 0;
                        }
                    }
                }
            }

            if (
                descriptors[control_index].revents
                & (POLLERR | POLLHUP)
            ) {
                break;
            }

            if (
                (
                    descriptors[master_index].revents
                    & (POLLERR | POLLHUP)
                )
                && !(descriptors[master_index].revents & POLLIN)
            ) {
                break;
            }
        }

        pid_t waited = waitpid(
            child,
            &child_status,
            WNOHANG
        );

        if (waited == child) {
            child_finished = 1;
            break;
        }

        if (waited < 0 && errno != EINTR) {
            child_finished = 1;
            break;
        }
    }

    if (!child_finished) {
        (void) kill(child, SIGHUP);
        (void) kill(child, SIGTERM);

        if (
            waitpid(child, &child_status, 0) < 0
            && errno != ECHILD
        ) {
            perror("waitpid");
        }
    }

    close(control);
    close(master);

    if (WIFEXITED(child_status)) {
        return WEXITSTATUS(child_status);
    }

    if (WIFSIGNALED(child_status)) {
        return 128 + WTERMSIG(child_status);
    }

    return stop_requested ? 130 : 1;
}
