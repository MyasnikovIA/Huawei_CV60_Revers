package ru.miacomsoft.cv60.usb;

import java.nio.ByteBuffer;
import java.util.Random;

/**
 * Builds the 31-byte vendor SCSI command block used by the CV60 camera.
 *
 * <pre>
 *  0..3   magic "USBC"
 *  4..7   random tag (returned in the CSW)
 *  8..11  data-stage length, little-endian
 *  12     direction: 0x80 = device-to-host, 0x00 = host-to-device
 *  13     reserved
 *  14     CDB length (always 16)
 *  15..30 16-byte command block
 * </pre>
 */
public final class ScsiCommandBuilder {
    private static final int MAGIC = 1431519811; // 0x55534243, ASCII "USBC"
    private static final int CDB_LENGTH = 16;
    private static final int COMMAND_BLOCK_SIZE = 31;

    private final int dataLength;
    private final byte direction;
    private final int tag;
    private final byte[] cdb = new byte[CDB_LENGTH];

    public ScsiCommandBuilder(int dataLength, byte direction, int tag) {
        this.dataLength = dataLength;
        this.direction = direction;
        this.tag = tag == 0 ? 1 : tag;
    }

    public ScsiCommandBuilder(int dataLength, byte direction) {
        this(dataLength, direction, new Random().nextInt());
    }

    public int getTag() {
        return tag;
    }

    public void setCommand(byte[] command) {
        if (command == null) {
            return;
        }
        System.arraycopy(command, 0, cdb, 0, Math.min(command.length, cdb.length));
    }

    public byte[] build() {
        ByteBuffer buffer = ByteBuffer.allocate(COMMAND_BLOCK_SIZE);
        buffer.putInt(MAGIC);
        buffer.putInt(tag);
        buffer.putInt(Integer.reverseBytes(dataLength));
        buffer.put(direction);
        buffer.put((byte) 0);
        buffer.put((byte) CDB_LENGTH);
        buffer.put(cdb);
        return buffer.array();
    }
}
