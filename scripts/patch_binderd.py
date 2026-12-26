#!/usr/bin/env python3
"""Two corrections to Wayondroid's binderd (MIT), where it differs from the kernel's binder.

1. A read decides once whether the thread may take work meant for the whole process, before it takes
   any. binderd asked again after each item, so a thread that sent a oneway call and emptied its own
   queue got, behind BR_TRANSACTION_COMPLETE, a call or a reference change of somebody else. libbinder
   stops reading at BR_TRANSACTION_COMPLETE and looks at the rest with the thread's next call only:
   the caller waits that long, and an object that a late BR_ACQUIRE names may be gone (system_server
   crashes in RefBase::incStrong).

2. A strong reference that is still to be reported goes to the thread that sends the object, also when
   it is queued elsewhere already, so that thread reads it before the call returns.

Usage:  python -I scripts/patch_binderd.py <wayondroid-source>/tawcroot/binderd/binderd.c
"""
import sys

EDITS = [
    ("""	uint64_t start_len = o->len;
	bool done = false;
	while (!done) {
""", """	uint64_t start_len = o->len;
	bool done = false;
	const bool nb_proc_work = wait_for_proc_work(th);
	while (!done) {
"""),
    ("		} else if (wait_for_proc_work(th) && !list_empty(&p->todo)) {\n",
     "		} else if (nb_proc_work && !list_empty(&p->todo)) {\n"),
    ("""		if (!n->has_strong) queue_node_work(n, target);
""", """		if (!n->has_strong) {
			if (target && target->proc == n->proc) list_del(&n->work.entry);
			queue_node_work(n, target);
		}
"""),
]

path = sys.argv[1]
with open(path, encoding="utf-8", newline="") as f:
    text = f.read()
for old, new in EDITS:
    if text.count(old) != 1:
        raise SystemExit(f"unexpected source: {old.strip().splitlines()[0]}")
    text = text.replace(old, new)
with open(path, "w", encoding="utf-8", newline="") as f:
    f.write(text)
