// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

#include <grp.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/capability.h>
#include <unistd.h>

enum { SHELL_ID = 2000, INET_GROUP = 3003, MAX_SHELL_GROUPS = 1024 };
// The Android ADB shell's supplementary groups, including inet for network access.
static const gid_t shell_groups[] = {
    1004, 1007, 1011, 1015, 1028, 1078, 1079, 3001, 3002, INET_GROUP, 3006, 3009, 3011, 3012,
};
enum { SHELL_GROUP_COUNT = sizeof(shell_groups) / sizeof(shell_groups[0]) };

static bool has_shell_groups(void) {
    // Query the actual group count dynamically: Android 17 and OEM builds can assign additional
    // non-root supplementary groups beyond the AOSP baseline.
    int count = getgroups(0, NULL);
    if (count <= 0 || count > MAX_SHELL_GROUPS) return false;
    gid_t *groups = calloc((size_t) count, sizeof(gid_t));
    if (groups == NULL) return false;
    int actual = getgroups(count, groups);
    bool has_inet = false;
    bool has_root_group = false;
    for (int i = 0; i < actual; i++) {
        if (groups[i] == 0) {
            has_root_group = true;
            break;
        }
        if (groups[i] == INET_GROUP) has_inet = true;
    }
    free(groups);
    return actual > 0 && !has_root_group && has_inet;
}

static bool has_shell_ids(void) {
    uid_t real_uid, effective_uid, saved_uid;
    gid_t real_gid, effective_gid, saved_gid;
    return getresuid(&real_uid, &effective_uid, &saved_uid) == 0 &&
           getresgid(&real_gid, &effective_gid, &saved_gid) == 0 &&
           real_uid == SHELL_ID && effective_uid == SHELL_ID && saved_uid == SHELL_ID &&
           real_gid == SHELL_ID && effective_gid == SHELL_ID && saved_gid == SHELL_ID;
}

int main(int argc, char **argv) {
    if (argc != 2) return 1;
    if (geteuid() == 0 &&
        (setgroups(SHELL_GROUP_COUNT, shell_groups) != 0 ||
         setresgid(SHELL_ID, SHELL_ID, SHELL_ID) != 0 ||
         setresuid(SHELL_ID, SHELL_ID, SHELL_ID) != 0)) {
        perror("mingji shell: switch identity");
        return 1;
    }
    if (!has_shell_ids() || !has_shell_groups()) {
        fputs("mingji shell: unexpected user or groups\n", stderr);
        return 1;
    }

    // Clear permitted, effective and inheritable capabilities. Clearing the permitted and inheritable
    // sets also clears ambient capabilities. No-new-privileges is not set: the ADB shell has no such
    // flag, and with it SELinux refuses the domain changes the shell makes, such as into perfetto's for
    // call tracing.
    struct __user_cap_header_struct header = { .version = _LINUX_CAPABILITY_VERSION_3 };
    struct __user_cap_data_struct current_caps[_LINUX_CAPABILITY_U32S_3] = {0};
    struct __user_cap_data_struct empty_caps[_LINUX_CAPABILITY_U32S_3] = {0};
    bool has_caps = true;
    if (capget(&header, current_caps) == 0) {
        has_caps = false;
        for (size_t i = 0; i < _LINUX_CAPABILITY_U32S_3; i++) {
            if (current_caps[i].effective != 0 ||
                current_caps[i].permitted != 0 ||
                current_caps[i].inheritable != 0) {
                has_caps = true;
                break;
            }
        }
    }
    if (has_caps && capset(&header, empty_caps) != 0) {
        perror("mingji shell: drop privileges");
        return 1;
    }
    execl("/system/bin/sh", "sh", "-c", argv[1], (char *) NULL);
    perror("mingji shell: start shell");
    return 1;
}
