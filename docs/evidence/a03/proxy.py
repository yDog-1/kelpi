import select
import socket
import socketserver
import threading


class Proxy:
    def __init__(self, target_port, mode):
        self.target_port = target_port
        self.mode = mode
        self.lock = threading.Lock()
        self.allowed = True
        self.connections = set()
        self.events = []
        self.closed = False
        self.listener = socket.socket()
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen()
        self.port = self.listener.getsockname()[1]
        threading.Thread(target=self.accept, daemon=True).start()

    def accept(self):
        while True:
            try:
                client, _ = self.listener.accept()
            except OSError:
                return
            with self.lock:
                if self.closed or not self.allowed:
                    if not self.closed:
                        self.events.append("rejected")
                    client.close()
                    continue
                try:
                    upstream = socket.create_connection(("127.0.0.1", self.target_port), timeout=5)
                    upstream.settimeout(None)
                except OSError:
                    client.close()
                    continue
                self.connections.add((client, upstream))
                threading.Thread(target=self.relay, args=(client, upstream), daemon=True).start()

    def relay(self, client, upstream):
        try:
            while True:
                ready, _, _ = select.select([client, upstream], [], [])
                for source in ready:
                    data = source.recv(65536)
                    if not data:
                        return
                    (upstream if source is client else client).sendall(data)
        except (OSError, ValueError):
            pass
        finally:
            with self.lock:
                self.connections.discard((client, upstream))
            for sock in (client, upstream):
                sock.close()

    def command(self, command):
        with self.lock:
            if command == "cut":
                if self.mode == "no-cut":
                    self.events.append("cut skipped")
                    return "cut:skipped"
                self.allowed = False
                count = 0
                for client, upstream in self.connections:
                    try:
                        client.shutdown(socket.SHUT_RDWR)
                        count += 1
                    except OSError:
                        pass
                    try:
                        upstream.shutdown(socket.SHUT_RDWR)
                    except OSError:
                        pass
                self.events.append(f"cut shutdown={count}")
                return f"cut:{count}"
            if command == "restore":
                if self.mode != "no-restore":
                    self.allowed = True
                self.events.append(f"restore allowed={self.allowed}")
                return "ok"
            return "error"

    def close(self):
        with self.lock:
            self.closed = True
            self.allowed = False
            for pair in self.connections:
                for sock in pair:
                    try:
                        sock.shutdown(socket.SHUT_RDWR)
                    except OSError:
                        pass
                    sock.close()
            self.connections.clear()
            try:
                self.listener.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            self.listener.close()


def controller(proxy):
    class Handler(socketserver.StreamRequestHandler):
        def handle(self):
            self.request.settimeout(2)
            try:
                command = self.rfile.readline(32).decode().strip()
                self.wfile.write((proxy.command(command) + "\n").encode())
            except (OSError, UnicodeError):
                pass

    class Server(socketserver.ThreadingTCPServer):
        daemon_threads = True

    server = Server(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server
