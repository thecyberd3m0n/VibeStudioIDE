/* SysV shm emulation on mmap'd files. For kernels without SysV IPC. */
#define _GNU_SOURCE
#include <sys/types.h>
#include <sys/ipc.h>
#include <sys/shm.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <fcntl.h>
#include <unistd.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define MAXMAP 256
static struct { void *addr; size_t len; } maps[MAXMAP];

static const char *dir(void) {
  const char *d = getenv("VIBE_IPC_DIR");
  if (!d || !*d) d = getenv("TMPDIR");
  if (!d || !*d) d = "/var/tmp";
  return d;
}
static void path_for(int id, char *buf, size_t n) { snprintf(buf, n, "%s/vibe-shm-%d", dir(), id); }

int shmget(key_t key, size_t size, int flags) {
  int id; char p[512]; int fd;
  if (key == IPC_PRIVATE) {
    do {
      id = (int)((((unsigned)getpid() << 12) ^ (unsigned)rand() ^ (unsigned)time(NULL)) & 0x7fffffff);
      if (!id) id = 1;
      path_for(id, p, sizeof p);
      fd = open(p, O_RDWR | O_CREAT | O_EXCL, 0600);
    } while (fd < 0 && errno == EEXIST);
  } else {
    id = (int)((unsigned)key & 0x7fffffff); if (!id) id = 1;
    path_for(id, p, sizeof p);
    if (flags & IPC_CREAT) fd = open(p, O_RDWR | O_CREAT | ((flags & IPC_EXCL) ? O_EXCL : 0), 0600);
    else fd = open(p, O_RDWR);
    if (fd < 0 && errno == ENOENT && !(flags & IPC_CREAT)) return -1;
  }
  if (fd < 0) return -1;
  struct stat st; fstat(fd, &st);
  if (st.st_size == 0) { if (ftruncate(fd, size) < 0) { int e = errno; close(fd); unlink(p); errno = e; return -1; } }
  else if ((size_t)st.st_size < size) { close(fd); errno = EINVAL; return -1; }
  close(fd);
  return id;
}

void *shmat(int id, const void *addr, int flags) {
  char p[512]; path_for(id, p, sizeof p);
  int fd = open(p, (flags & SHM_RDONLY) ? O_RDONLY : O_RDWR);
  if (fd < 0) { errno = EINVAL; return (void *)-1; }
  struct stat st; fstat(fd, &st);
  void *a = mmap((void *)addr, st.st_size, PROT_READ | ((flags & SHM_RDONLY) ? 0 : PROT_WRITE),
                 MAP_SHARED | (addr ? MAP_FIXED : 0), fd, 0);
  close(fd);
  if (a == MAP_FAILED) return (void *)-1;
  for (int i = 0; i < MAXMAP; i++) if (!maps[i].addr) { maps[i].addr = a; maps[i].len = st.st_size; break; }
  return a;
}

int shmdt(const void *addr) {
  for (int i = 0; i < MAXMAP; i++) if (maps[i].addr == addr) {
    munmap(maps[i].addr, maps[i].len); maps[i].addr = NULL; return 0; }
  errno = EINVAL; return -1;
}

int shmctl(int id, int cmd, struct shmid_ds *buf) {
  char p[512]; path_for(id, p, sizeof p);
  if (cmd == IPC_RMID) { if (unlink(p) < 0) { errno = EINVAL; return -1; } return 0; }
  if (cmd == IPC_STAT) {
    struct stat st; if (stat(p, &st) < 0) { errno = EINVAL; return -1; }
    memset(buf, 0, sizeof *buf);
    buf->shm_segsz = st.st_size; buf->shm_nattch = 0;  /* attach count not tracked */
    buf->shm_perm.uid = st.st_uid; buf->shm_perm.gid = st.st_gid; buf->shm_perm.mode = st.st_mode & 0777;
    return 0;
  }
  errno = EINVAL; return -1;
}
