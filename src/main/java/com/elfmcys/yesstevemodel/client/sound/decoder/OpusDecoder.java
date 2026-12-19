package com.elfmcys.yesstevemodel.client.sound.decoder;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.lib.gagravarr.ogg.OggFile;
import com.elfmcys.yesstevemodel.lib.gagravarr.opus.OpusAudioData;
import com.elfmcys.yesstevemodel.lib.gagravarr.opus.OpusFile;
import io.netty.buffer.ByteBufInputStream;
import io.netty.buffer.Unpooled;

import javax.sound.sampled.UnsupportedAudioFileException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

public class OpusDecoder {
    // Opus 单帧最长 120ms，48kHz 下即 5760 采样/声道
    private static final int MAX_FRAME_SIZE = 5760;
    private static final int SAMPLE_RATE = 48000;

    // 钉住输入的 direct buffer，防止解码期间被 GC
    @SuppressWarnings("unused")
    private volatile ByteBuffer soundData;

    private boolean inputSet;
    private int channels;
    private OggFile oggFile;
    private OpusFile opusFile;
    private com.elfmcys.yesstevemodel.lib.concentus.OpusDecoder opusDecoder;
    private ByteBuffer opusPcmBuffer;
    private ShortBuffer opusPcmShortBuffer;
    private short[] decodePcmArray;

    public OpusDecoder() {
    }

    public void init(ByteBuffer data) throws UnsupportedAudioFileException {
        if (!data.isDirect()) {
            throw new IllegalArgumentException("input is not direct buffer");
        }
        try {
            this.oggFile = new OggFile(new ByteBufInputStream(Unpooled.wrappedBuffer(data.slice())));
            try {
                this.opusFile = new OpusFile(this.oggFile);
            } catch (IllegalArgumentException e) {
                throw new UnsupportedAudioFileException("File is not a valid Opus audio stream.");
            }

            this.channels = this.opusFile.getInfo().getNumChannels();
            if (this.channels != 1 && this.channels != 2) {
                throw new UnsupportedAudioFileException("Unsupported Opus channels: " + this.channels);
            }

            this.opusDecoder = new com.elfmcys.yesstevemodel.lib.concentus.OpusDecoder(SAMPLE_RATE, this.channels);
            this.decodePcmArray = new short[MAX_FRAME_SIZE * this.channels];

            if (this.opusPcmBuffer == null || this.opusPcmBuffer.capacity() < this.decodePcmArray.length * 2) {
                this.opusPcmBuffer = ByteBuffer.allocateDirect(this.decodePcmArray.length * 2).order(ByteOrder.nativeOrder());
                this.opusPcmShortBuffer = this.opusPcmBuffer.asShortBuffer();
            }
            this.opusPcmBuffer.position(0);
            this.opusPcmBuffer.limit(0);

            this.inputSet = true;
            this.soundData = data;
        } catch (UnsupportedAudioFileException e) {
            this.closeEngines();
            throw e;
        } catch (Exception e) {
            this.closeEngines();
            YesSteveModel.LOGGER.error("Failed to init opus decoder", e);
            throw new UnsupportedAudioFileException(e.getMessage());
        }
    }

    public int decode(ByteBuffer dst) {
        if (!dst.isDirect()) {
            throw new IllegalArgumentException("output is not direct buffer");
        }
        if (!this.inputSet || this.opusDecoder == null) {
            return -1;
        }
        try {
            // 输出 48kHz 16bit 单声道小端 PCM
            dst.order(ByteOrder.LITTLE_ENDIAN);
            int bytesWritten = 0;

            while (dst.remaining() >= 2) {
                if (this.opusPcmBuffer.hasRemaining()) {
                    if (this.channels == 2) {
                        // 立体声混音成单声道
                        while (this.opusPcmBuffer.remaining() >= 4 && dst.remaining() >= 2) {
                            short left = this.opusPcmBuffer.getShort();
                            short right = this.opusPcmBuffer.getShort();
                            dst.putShort((short) ((left + right) / 2));
                            bytesWritten += 2;
                        }
                    } else {
                        while (this.opusPcmBuffer.hasRemaining() && dst.remaining() >= 2) {
                            dst.putShort(this.opusPcmBuffer.getShort());
                            bytesWritten += 2;
                        }
                    }
                    if (dst.remaining() < 2) {
                        break;
                    }
                }

                OpusAudioData audioData = this.opusFile.getNextAudioPacket();
                if (audioData == null) {
                    // EOF
                    break;
                }
                byte[] packet = audioData.getData();
                if (packet == null || packet.length == 0) {
                    continue;
                }

                try {
                    int decodedSamplesPerChannel = this.opusDecoder.decode(packet, 0, packet.length, this.decodePcmArray, 0, MAX_FRAME_SIZE, false);
                    if (decodedSamplesPerChannel > 0) {
                        int totalShorts = decodedSamplesPerChannel * this.channels;
                        this.opusPcmBuffer.clear();
                        this.opusPcmShortBuffer.clear();
                        this.opusPcmShortBuffer.put(this.decodePcmArray, 0, totalShorts);
                        this.opusPcmBuffer.position(0);
                        this.opusPcmBuffer.limit(totalShorts * 2);
                    }
                } catch (Exception e) {
                    YesSteveModel.LOGGER.error("Opus decode error on valid payload", e);
                }
            }
            return bytesWritten;
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("Opus decode error", e);
            return -1;
        }
    }

    public void reset() {
        this.inputSet = false;
        this.soundData = null;
        this.closeEngines();
    }

    public void destroy() {
        this.reset();
    }

    private void closeEngines() {
        try {
            if (this.opusFile != null) {
                this.opusFile.close();
            }
            if (this.oggFile != null) {
                this.oggFile.close();
            }
        } catch (Exception ignored) {
        }
        this.opusDecoder = null;
        this.opusFile = null;
        this.oggFile = null;
        if (this.opusPcmBuffer != null) {
            this.opusPcmBuffer.clear();
        }
    }
}
