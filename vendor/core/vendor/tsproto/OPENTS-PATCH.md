# OpenTS Android transport patch

Imported from ReSpeak/tsclientlib commit `ee3bc6f45a7137db7793ba5593a321df400d53e5`. The packet and type dependencies continue to use that Git revision.

The Android receive reorder window allows a larger bounded login burst. The receiver keeps one packet per sequence number and looks up the next packet by sequence number, so duplicate retransmissions do not consume extra queue slots. Other hosts retain the upstream window size.
