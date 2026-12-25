import queue, socket, sys, threading, time
listen, target, one_way = int(sys.argv[1]), int(sys.argv[2]), float(sys.argv[3]) / 1000
def pump(a, b):
    q = queue.Queue()
    def out():
        while True:
            at, d = q.get()
            time.sleep(max(0, at - time.perf_counter()))
            try:
                if not d: b.shutdown(socket.SHUT_WR); return
                b.sendall(d)
            except OSError: return
    threading.Thread(target=out, daemon=True).start()
    while True:
        try: d = a.recv(65536)
        except OSError: d = b""
        q.put((time.perf_counter() + one_way, d))
        if not d: return
s = socket.create_server(("127.0.0.1", listen))
while True:
    c, _ = s.accept(); t = socket.create_connection(("127.0.0.1", target))
    for x in (c, t): x.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    for p in ((c, t), (t, c)): threading.Thread(target=pump, args=p, daemon=True).start()
