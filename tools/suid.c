#define _GNU_SOURCE
#include <errno.h>
#include <grp.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

/*
 * Minimal privilege-drop wrapper for running app_process / pm under uid 1000 or 2000
 * from a uid=0 GhostLock shell (after switching SELinux context to u:r:shell:s0).
 * Usage: suid <uid> <gid> <command> [args...]
 */
static int parse_id(const char *text, unsigned long *out) {
    char *end = NULL;
    unsigned long value;

    if (text == NULL || *text == '\0') return -1;
    errno = 0;
    value = strtoul(text, &end, 10);
    if (errno != 0 || end == text || *end != '\0' || value > 2000000UL) {
        return -1;
    }
    *out = value;
    return 0;
}

int main(int argc, char **argv) {
    if (argc < 4) {
        fprintf(stderr, "Usage: %s <uid> <gid> <cmd> [args...]\n", argc > 0 ? argv[0] : "suid");
        return 1;
    }
    unsigned long uid_value = 0;
    unsigned long gid_value = 0;
    if (parse_id(argv[1], &uid_value) != 0 || parse_id(argv[2], &gid_value) != 0) {
        fprintf(stderr, "suid: invalid uid/gid\n");
        return 1;
    }
    uid_t uid = (uid_t)uid_value;
    gid_t gid = (gid_t)gid_value;
    if (setgroups(0, NULL) != 0) {
        perror("setgroups");
        return 1;
    }
    if (setresgid(gid, gid, gid) != 0) {
        perror("setresgid");
        return 1;
    }
    if (setresuid(uid, uid, uid) != 0) {
        perror("setresuid");
        return 1;
    }
    execvp(argv[3], &argv[3]);
    perror("execvp");
    return 127;
}
