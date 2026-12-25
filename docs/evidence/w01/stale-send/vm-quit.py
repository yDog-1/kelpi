import json
import socket
import sys

with socket.socket(socket.AF_UNIX) as connection:
    connection.settimeout(4)
    connection.connect(sys.argv[1])
    with connection.makefile('rwb') as stream:
        assert 'QMP' in json.loads(stream.readline())
        for command in ('qmp_capabilities', 'quit'):
            stream.write(json.dumps({'execute': command}).encode() + b'\n')
            stream.flush()
            while 'event' in (reply := json.loads(stream.readline())):
                pass
            assert 'return' in reply, command
