package com.eveningoutpost.dexdrip.g5model;

import com.eveningoutpost.dexdrip.models.JoH;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;

import java.lang.reflect.Type;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Queue backups historically restored BaseMessage, losing command identity and
 * start time. Recreate only the three supported native commands, including old
 * backups that contain just their wire packet.
 */
final class NativeCommandDeserializer implements JsonDeserializer<BaseMessage> {
    @Override
    public BaseMessage deserialize(JsonElement json, Type type, JsonDeserializationContext context) {
        BaseMessage raw = JoH.defaultGsonInstance().fromJson(json, BaseMessage.class);
        byte[] packet = raw.byteSequence;
        if (packet == null || packet.length < 3 || !raw.checkCRC(packet)) {
            throw new JsonParseException("Invalid native command packet");
        }
        ByteBuffer bytes = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
        BaseMessage command;
        switch (packet[0]) {
            case 0x26:
                if (packet.length != 11 && packet.length != 13 && packet.length != 17) {
                    throw new JsonParseException("Invalid native start packet length");
                }
                long start = json.getAsJsonObject().has("startTime")
                        ? json.getAsJsonObject().get("startTime").getAsLong()
                        : Integer.toUnsignedLong(bytes.getInt(5)) * 1000;
                command = new SessionStartTxMessage(start, bytes.getInt(1));
                break;
            case 0x28:
                if (packet.length != 7) throw new JsonParseException("Invalid native stop packet length");
                command = new SessionStopTxMessage(bytes.getInt(1));
                break;
            case 0x34:
                if (packet.length != 9) throw new JsonParseException("Invalid native calibration packet length");
                int glucose = bytes.getShort(1) & 0xffff;
                if (glucose < 40 || glucose > 400) throw new JsonParseException("Invalid native calibration value");
                command = new CalibrateTxMessage(glucose, bytes.getInt(3));
                break;
            default:
                throw new JsonParseException("Unsupported native command");
        }
        command.byteSequence = packet;
        command.postExecuteGuardTime = raw.postExecuteGuardTime;
        return command;
    }
}
