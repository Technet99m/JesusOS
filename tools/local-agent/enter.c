// Disposable Android userdebug emulator bootstrap. Never install setuid.
// Run only from a fresh root-owned staging directory, after verifying its
// inputs.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <linux/capability.h>
#include <sched.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>

static void check(int result, const char *step) {
  if (result < 0) {
    fprintf(stderr, "bootstrap:%s errno=%d\n", step, errno);
    _exit(100);
  }
}

static void device(const char *name) {
  char source[64], target[64];
  snprintf(source, sizeof source, "/dev/%s", name);
  snprintf(target, sizeof target, "dev/%s", name);
  int fd = open(target, O_CREAT | O_CLOEXEC | O_NOFOLLOW | O_RDWR, 0600);
  check(fd, "device-file");
  close(fd);
  check(mount(source, target, NULL, MS_BIND, NULL), "device-mount");
}

static void private_dir(const char *name) {
  int fd = open(name, O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
  check(fd, "profile");
  check(fchown(fd, 5901, 5901), "owner");
  check(fchmod(fd, 0700), "mode");
  close(fd);
}

int main(void) {
  struct stat st;
  if (getuid() || geteuid() || access("/system/bin/getprop", X_OK) ||
      access("/system/bin/app_process", X_OK) || lstat("root", &st) ||
      !S_ISDIR(st.st_mode) || st.st_uid || (st.st_mode & 0022))
    return 101;
  umask(0077);
  check(chdir("root"), "root");
  check(unshare(CLONE_NEWNS), "mount-namespace");
  int pidns = unshare(CLONE_NEWPID) == 0;
  if (!pidns && errno != EINVAL)
    check(-1, "pid-namespace");
  if (!pidns)
    check(prctl(PR_SET_CHILD_SUBREAPER, 1), "subreaper");
  check(mount(NULL, "/", NULL, MS_REC | MS_PRIVATE, NULL), "private");
  const pid_t child = fork();
  check(child, "fork");
  if (child) {
    int status;
    alarm(300);
    check(waitpid(child, &status, 0), "wait");
    return WIFEXITED(status) ? WEXITSTATUS(status) : 102;
  }
  check(prctl(PR_SET_PDEATHSIG, SIGKILL), "parent");
  const unsigned long flags = MS_NOSUID | MS_NODEV | MS_NOEXEC | MS_RDONLY;
  if (pidns)
    check(mount("proc", "proc", "proc", flags, NULL), "proc");
  else {
    check(mount("/proc", "proc", NULL, MS_BIND, NULL), "bind-proc");
    check(mount(NULL, "proc", NULL, MS_REMOUNT | MS_BIND | flags, NULL),
          "readonly-proc");
  }
  fprintf(stderr, "bootstrap:pidns=%d\n", pidns);
  check(mount("tmpfs", "dev", "tmpfs", MS_NOSUID | MS_NOEXEC,
              "mode=0755,size=4m"),
        "dev");
  device("null");
  device("zero");
  device("urandom");
  device("random");
  check(symlink("/proc/self/fd", "dev/fd"), "fd");
  check(mkdir("dev/shm", 0700), "shm");
  private_dir("dev/shm");
  private_dir("home/agent");
  private_dir("work");
  check(chroot("."), "chroot");
  check(chdir("/work"), "chdir");
  check(close_range(3, ~0U, 0), "descriptors");
  check(setrlimit(RLIMIT_CORE, &(struct rlimit){0, 0}), "core");
  check(prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0), "no-new-privs");
  check(setgroups(1, (gid_t[]){3003}), "groups");
  check(setresgid(5901, 5901, 5901), "gid");
  check(setresuid(5901, 5901, 5901), "uid");
  // Linux clears the parent death signal on credential changes.
  check(prctl(PR_SET_PDEATHSIG, SIGKILL), "lifetime");
  struct __user_cap_header_struct header = {_LINUX_CAPABILITY_VERSION_3, 0};
  struct __user_cap_data_struct caps[2] = {0};
  check(syscall(SYS_capset, &header, caps), "caps");
  if (getuid() != 5901 || getgid() != 5901 || (pidns && getpid() != 1))
    return 103;
  char *const env[] = {"HOME=/home/agent",
                       "USER=agent",
                       "LOGNAME=agent",
                       "PATH=/usr/local/bin:/usr/bin:/bin",
                       "LANG=C.UTF-8",
                       "TMPDIR=/tmp",
                       "TERM=dumb",
                       "SHELL=/bin/bash",
                       "CODEX_HOME=/home/agent/.codex",
                       "NO_COLOR=1",
                       "DISABLE_AUTOUPDATER=1",
                       NULL};
  execve("/bin/sh", (char *const[]){"sh", "/usr/local/bin/guest-check", NULL},
         env);
  check(-1, "guest");
}
