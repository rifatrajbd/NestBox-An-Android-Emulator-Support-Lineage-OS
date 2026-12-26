"""Nestbox patch for tawcroot (Wayondroid a45f80b): a waiting binder call sleeps until its answer.

A binder ioctl that waits for binderd polled two descriptors: its socket, and a signalfd that shows
when a signal for the guest arrives. The kernel keeps one list of signalfd waiters for a whole
process and wakes all of them for every signal any thread gets, whatever the signal. Under tawcroot
each trapped system call is a signal (SIGSYS), so every trapped call woke every waiting binder
thread: Android 10's system_server made 56,000 such wake-ups a second and used 2 to 4 cores for
them with nothing to do.

Now the kernel sends the waiting thread, and only it, a signal when its socket has something
(O_ASYNC with F_SETOWN_EX and F_SETSIG), and the thread waits with rt_sigtimedwait for that or for
one of the guest's signals. That neither runs the guest's handlers nor notices other threads'
SIGSYS. A guest signal it takes out is queued again as it was, and cancels the wait as before.
The signal used is SIGURG, which does nothing by default should one be left over. It has to be
blocked while the call runs; the trap handler blocks everything, the fast path now does it too in
processes without signal handlers.

A program may close its binder descriptor while its threads wait on it (the boot animation does, to
end them). The socket is gone then and signals nothing, so the closing thread wakes them itself.

If the socket cannot be set up like this the old way is used.

Usage: patch_tawcroot_wait.py <tawcroot dir>
"""
import sys

root = sys.argv[1]


def edit(name, swaps):
    path = root + "/src/" + name
    s = open(path, encoding="utf-8", newline="").read()
    for old, new in swaps:
        if s.count(old) != 1:
            raise SystemExit(name + ": not found: " + old[:60])
        s = s.replace(old, new)
    open(path, "w", encoding="utf-8", newline="").write(s)


edit("binder.c", [
    ("#define SIGSTOP_          19\n", """#define SIGSTOP_          19
/* nb_wait: "your socket has something", for one thread */
#define NB_WAKE_          23           /* SIGURG */
#define NB_WAKE_BIT_      (1ull << (NB_WAKE_ - 1))
#define F_SETFL_          4
#define F_SETSIG_         10
#define F_SETOWN_EX_      15
#define O_RDWR_ASYNC_     (2 | 0x2000)
"""),
    ("	int sigfd;            /* reserved, -1 until needed */\n",
     "	int async;            /* the kernel signals tid when sock has something */\n"
     "	int waiting;          /* tid is in nb_wait_done */\n"
     "	int sigfd;            /* reserved, -1 until needed (not async) */\n"),
    ("	t->sock = t->sigfd = -1;\n	t->binder = 0;\n", """	__atomic_store_n(&t->sock, -1, __ATOMIC_SEQ_CST);
	t->sigfd = -1;
	if (__atomic_exchange_n(&t->waiting, 0, __ATOMIC_SEQ_CST))
		TAWC_RAW(TAWC_SYS_tgkill, tawc_getpid(), t->tid, NB_WAKE_, 0, 0, 0);
	t->binder = 0;
"""),
    ("	slot->sigfd = -1;\n	slot->stage = stage;\n", """	slot->sigfd = -1;
	struct { int type, pid; } owner = { 0 /* F_OWNER_TID */, tid };
	slot->async = !TAWC_RAW(TAWC_SYS_fcntl, sock, F_SETOWN_EX_, (long)&owner, 0, 0, 0) &&
		      !TAWC_RAW(TAWC_SYS_fcntl, sock, F_SETSIG_, NB_WAKE_, 0, 0, 0) &&
		      !TAWC_RAW(TAWC_SYS_fcntl, sock, F_SETFL_, O_RDWR_ASYNC_, 0, 0, 0);
	slot->stage = stage;
"""),
    ("""/* Send the request in t->stage and wait for BW_DONE; the fds that come
""", """/* Waits for binderd's answer in *m without waking for other threads'
 * signals. Returns recv_msg's result. */
static long nb_wait_done(struct thread_slot *t, int sock, struct bw_msg *m, int *fds, int *nfds, ucontext_t *uc)
{
	uint64_t guest = uc ? ~*(uint64_t *)&uc->uc_sigmask : 0;
	guest &= ~((1ull << (SIGSYS_ - 1)) | (1ull << (SIGKILL_ - 1)) | (1ull << (SIGSTOP_ - 1)));
	long n;
	__atomic_store_n(&t->waiting, 1, __ATOMIC_SEQ_CST);
	for (;;) {
		if (__atomic_load_n(&t->sock, __ATOMIC_SEQ_CST) != sock) return TAWC_EBADF;  /* closed */
		_Alignas(8) unsigned char info[128];
		uint64_t set = guest | NB_WAKE_BIT_;
		struct { long sec, nsec; } limit = { 60, 0 };  /* only a safety net */
		long sig = TAWC_RAW(__NR_rt_sigtimedwait, (long)&set, (long)info, (long)&limit, 8, 0, 0);
		if (sig < 0 && sig != TAWC_EINTR && sig != TAWC_EAGAIN) {
			n = sig;
			break;
		}
		if (sig < 0 || sig == NB_WAKE_) {
			if (__atomic_load_n(&t->sock, __ATOMIC_SEQ_CST) != sock) return TAWC_EBADF;
			n = recv_msg(sock, m, fds, nfds, BW_MAX_FDS, MSG_DONTWAIT_);
			if (n != TAWC_EAGAIN && n != TAWC_EINTR) break;
			int code;
			memcpy(&code, info + 8, sizeof code);
			if (sig < 0 || code > 0 || !(guest & NB_WAKE_BIT_)) continue;
		}
		/* The guest's own: put it back, it is delivered when the call returns. */
		if (TAWC_RAW(__NR_rt_tgsigqueueinfo, tawc_getpid(), t->tid, sig, (long)info, 0, 0) < 0)
			TAWC_RAW(TAWC_SYS_tgkill, tawc_getpid(), t->tid, sig, 0, 0, 0);
		struct bw_msg c = { .magic = BW_MAGIC, .type = BW_CANCEL };
		if (send_msg(sock, &c, 0, 0)) {
			n = TAWC_EIO;
			break;
		}
		guest = 0;
	}
	__atomic_store_n(&t->waiting, 0, __ATOMIC_SEQ_CST);
	return n;
}

/* Send the request in t->stage and wait for BW_DONE; the fds that come
"""),
    ("	int cancelled = 0;\n	for (;;) {\n", "	int cancelled = 0;\n	long n;\n	if (t->async) {\n"
     "		n = nb_wait_done(t, t->sock, &m, fds, nfds, uc);\n		goto done;\n	}\n	for (;;) {\n"),
    ("		long n = TAWC_RAW(__NR_ppoll, (long)pf, pf[1].fd >= 0 ? 2 : 1, 0, 0, 8, 0);\n",
     "		n = TAWC_RAW(__NR_ppoll, (long)pf, pf[1].fd >= 0 ? 2 : 1, 0, 0, 8, 0);\n"),
    ("	long n = recv_msg(t->sock, &m, fds, nfds, BW_MAX_FDS, 0);\n	if (n != (long)sizeof m",
     "	n = recv_msg(t->sock, &m, fds, nfds, BW_MAX_FDS, 0);\ndone:\n	if (n != (long)sizeof m"),
])

edit("fastpath.c", [
    ("""		TAWC_RAW(TAWC_SYS_rt_sigprocmask, SIG_BLOCK, 0, (long)&old, 8,
			 0, 0);
""", """	{
		/* nb_wait: binder's wake-up must stay pending until it is waited for */
		uint64_t wake = (uint64_t)1 << (SIGURG - 1);
		TAWC_RAW(TAWC_SYS_rt_sigprocmask, SIG_BLOCK, (long)&wake,
			 (long)&old, 8, 0, 0);
	}
"""),
    ("""#if TAWCROOT_FASTPATH == 1
	if (mask)
		TAWC_RAW(TAWC_SYS_rt_sigprocmask, SIG_SETMASK, (long)&old, 0, 8,
			 0, 0);
#endif
""", """#if TAWCROOT_FASTPATH == 1
	if (mask || nr == TAWC_SYS_ioctl)
#else
	if (nr == TAWC_SYS_ioctl)
#endif
		TAWC_RAW(TAWC_SYS_rt_sigprocmask, SIG_SETMASK, (long)&old, 0, 8,
			 0, 0);
"""),
])
print("patched: waiting binder calls are woken alone")
