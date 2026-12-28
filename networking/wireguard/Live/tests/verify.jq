# Run with jq -se --arg id a -f verify.jq before.json silent.json after.json
def counters: [.requests_v4, .requests_v6, .dns_v4, .dns_v6];
def grew($a;$b): all(range(4); . as $i | ($a|counters)[$i] < ($b|counters)[$i]);
.[0] as $before | .[1] as $silent | .[2] as $after |
length == 3 and ($id | test("^[abcd]$")) and
all(.[]; .running and (.shared_address == false)) and
all(["a","b","c","d"][]; . as $key |
  $before[$key] as $x | $silent[$key] as $y | $after[$key] as $z |
  $x.last_handshake_unix > 0 and $z.state == "up" and $z.wrong_destination == 0 and
  grew($y;$z) and $z.tx_bytes > $y.tx_bytes and $z.rx_bytes > $y.rx_bytes and
  (if $key == $id then
     $x.state == "dropped" and $y.state == "dropped" and
     ($x|counters) == ($y|counters) and $y.dropped_datagrams > $x.dropped_datagrams and
     $z.last_handshake_unix > $x.last_handshake_unix
   else
     $x.state == "up" and $y.state == "up" and
     $z.dropped_datagrams == $x.dropped_datagrams and grew($x;$y)
   end))
