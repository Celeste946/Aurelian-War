"""极简 Source RCON 客户端（开发期验证专用）：python rcon.py <命令>"""
import socket, struct, sys

def packet(req_id, ptype, body):
    data = struct.pack('<ii', req_id, ptype) + body.encode('utf-8') + b'\x00\x00'
    return struct.pack('<i', len(data)) + data

def read_packet(sock):
    ln = struct.unpack('<i', sock.recv(4))[0]
    data = b''
    while len(data) < ln:
        data += sock.recv(ln - len(data))
    rid, ptype = struct.unpack('<ii', data[:8])
    return rid, ptype, data[8:-2].decode('utf-8', 'replace')

def main():
    cmd = sys.argv[1] if len(sys.argv) > 1 else 'list'
    s = socket.create_connection(('127.0.0.1', 25575), timeout=5)
    s.sendall(packet(1, 3, 'icbmtest'))          # 认证
    rid, _, _ = read_packet(s)
    if rid == -1:
        print('auth failed'); return
    s.sendall(packet(2, 2, cmd))                  # 执行命令
    rid, ptype, body = read_packet(s)
    print(body)
    s.close()

main()
