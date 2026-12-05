"""Sends commands to a running Minecraft server through its remote console (RCON) and prints
the answers. Used by the server test. Usage: rcon.py PORT PASSWORD COMMAND..."""
import socket
import struct
import sys


def packet(request_id, kind, body):
    data = struct.pack('<ii', request_id, kind) + body.encode('utf-8') + b'\x00\x00'
    return struct.pack('<i', len(data)) + data


def receive(sock):
    size = struct.unpack('<i', sock.recv(4))[0]
    data = b''
    while len(data) < size:
        data += sock.recv(size - len(data))
    request_id, kind = struct.unpack('<ii', data[:8])
    return request_id, data[8:-2].decode('utf-8', 'replace')


def main():
    port, password, commands = int(sys.argv[1]), sys.argv[2], sys.argv[3:]
    with socket.create_connection(('127.0.0.1', port), timeout=20) as sock:
        sock.sendall(packet(1, 3, password))
        if receive(sock)[0] == -1:
            print('RCON: wrong password')
            sys.exit(1)
        for i, command in enumerate(commands, start=2):
            sock.sendall(packet(i, 2, command))
            print('> ' + command)
            print(receive(sock)[1])


if __name__ == '__main__':
    main()
