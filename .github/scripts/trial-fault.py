import sys

s = open(sys.argv[1], encoding="utf-8").read()
mark = "            assertThat(callAsAnother(socket))"
assert s.count(mark) == 1
s = s.replace(mark, """            run(
                    WINDOWS
                            ? List.of("icacls", socket.toString(), "/grant", "*S-1-1-0:F")
                            : List.of("chmod", "-R", "a+rwx", socket.getParent().toString()),
                    "");
""" + mark)
open(sys.argv[1], "w", encoding="utf-8", newline="").write(s)
