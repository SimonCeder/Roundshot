package com.roundshot.desktop;

import com.roundshot.core.UnitClass;
import com.roundshot.core.UnitType;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Sound effects from {@code assets/sfx/}, attached to the animation
 * cue hooks. The owner supplied MP3s; {@code javax.sound.sampled}
 * cannot decode MP3, so the game plays WAV conversions of the same
 * files (mono 44.1 kHz, see {@code tools/convert_sfx.sh}) and needs
 * no decoder dependency. Missing or corrupt files, and machines
 * without an audio device, simply stay silent.
 *
 * <p>Clips are decoded to PCM once at load. Each play runs on a
 * daemon thread with its own line, so plays overlap freely (the
 * three staggered cannon shots, a volley over a retreat). Source
 * clips run 1.5-3.8 s, longer than the animation steps they mark,
 * so every play is truncated to a per-effect maximum with a short
 * fade-out instead of ringing over the next orders.
 */
final class SoundPlayer {
    /** The owner's effect files, by base name in assets/sfx/. */
    enum Sfx {
        CANNON("cannon", 0.50, 950),
        CAVALRY_CHARGE("cavalrycharge", 0.85, 1700),
        DRUMROLL("drumroll", 1.30, 1700),
        GALOPP("galopp", 1.15, 1150),
        HIGHLAND_CHARGE("highlandcharge", 0.85, 1700),
        MARCH("march", 1.05, 1150),
        SKIRMISH("skirmish", 0.85, 1450),
        VOLLEY("volley", 0.90, 1450),
        WAGON("wagon", 1.60, 1250);

        final String baseName;
        /** Levelling gain: the source clips differ by ~17 dB mean. */
        final double gain;
        /** Longest a play may ring before fading out. */
        final long maxMillis;

        Sfx(String baseName, double gain, long maxMillis) {
            this.baseName = baseName;
            this.gain = gain;
            this.maxMillis = maxMillis;
        }
    }

    /** User-facing volume setting (View menu, persisted). */
    enum Volume {
        OFF("Off", 0.0), LOW("Low", 0.35),
        MEDIUM("Medium", 0.7), HIGH("High", 1.0);

        private final String label;
        private final double level;
        Volume(String label, double level) {
            this.label = label;
            this.level = level;
        }
        String label() { return label; }
        double level() { return level; }
    }

    private record Clip(AudioFormat format, byte[] pcm) {}

    private final Map<Sfx, Clip> clips = new EnumMap<>(Sfx.class);
    private final ExecutorService threads = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "hm-sfx");
        t.setDaemon(true);
        return t;
    });
    private volatile Volume volume = Volume.MEDIUM;

    private SoundPlayer() {}

    /** Loads every effect found under assets/sfx/ (or ../assets/sfx/). */
    static SoundPlayer load() {
        SoundPlayer player = new SoundPlayer();
        for (Path base : new Path[]{Path.of("assets", "sfx"),
                Path.of("..", "assets", "sfx")}) {
            if (!Files.isDirectory(base)) continue;
            for (Sfx sfx : Sfx.values()) {
                Path wav = base.resolve(sfx.baseName + ".wav");
                if (Files.isRegularFile(wav)) {
                    Clip clip = decode(wav);
                    if (clip != null) player.clips.put(sfx, clip);
                }
            }
            if (!player.clips.isEmpty()) break;
        }
        return player;
    }

    /** Test hook: load from an explicit directory. */
    static SoundPlayer loadFrom(Path dir) {
        SoundPlayer player = new SoundPlayer();
        for (Sfx sfx : Sfx.values()) {
            Path wav = dir.resolve(sfx.baseName + ".wav");
            if (Files.isRegularFile(wav)) {
                Clip clip = decode(wav);
                if (clip != null) player.clips.put(sfx, clip);
            }
        }
        return player;
    }

    int loadedCount() { return clips.size(); }
    Volume volume() { return volume; }
    void setVolume(Volume newVolume) {
        volume = newVolume == null ? Volume.MEDIUM : newVolume;
    }

    private static Clip decode(Path wav) {
        try (AudioInputStream in = AudioSystem.getAudioInputStream(wav.toFile())) {
            AudioFormat src = in.getFormat();
            AudioFormat pcm = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED,
                    src.getSampleRate(), 16, src.getChannels(),
                    src.getChannels() * 2, src.getSampleRate(), false);
            try (AudioInputStream converted =
                         AudioSystem.getAudioInputStream(pcm, in)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                converted.transferTo(out);
                return new Clip(pcm, out.toByteArray());
            }
        } catch (Exception e) {
            return null; // missing/corrupt effect: stay silent
        }
    }

    /**
     * Which effect a cue plays, or null for silence. Movement sounds
     * follow the piece: horsemen gallop, artillery and baggage roll
     * with the wagons, foot marches, a lone leader rides (gallop).
     * Fire: LI/EL volley, everyone else skirmishes, cannons boom.
     * Charges and close combat: cavalry and Highlanders have their
     * own charge sounds, other foot uses its fire sound in melee.
     * Impact (morale shake / elimination burst) adds nothing over
     * the fire or clash that caused it; rally is a short drumroll.
     */
    static Sfx sfxFor(Animation.Cue cue) {
        UnitType type = cue.type();
        return switch (cue.kind()) {
            case MOVE, RETREAT, ESCAPE -> movementSfx(cue);
            case CHARGE -> chargeSfx(cue);
            case CLOSE_COMBAT -> type != null
                    && (type.unitClass() == UnitClass.HORSEMEN
                        || type == UnitType.HL)
                    ? chargeSfx(cue) : fireSfx(cue);
            case VOLLEY -> type == UnitType.LI || type == UnitType.EL
                    ? Sfx.VOLLEY : Sfx.SKIRMISH;
            case SPORADIC_FIRE -> Sfx.SKIRMISH;
            case CANNON -> Sfx.CANNON;
            case RALLY -> Sfx.DRUMROLL;
            case IMPACT -> null;
        };
    }

    private static Sfx movementSfx(Animation.Cue cue) {
        if (cue.baggage()) return Sfx.WAGON;
        if (cue.leader()) return Sfx.GALOPP;
        UnitType type = cue.type();
        if (type == null) return Sfx.MARCH;
        return switch (type.unitClass()) {
            case HORSEMEN -> Sfx.GALOPP;
            case CANNONS -> Sfx.WAGON;
            case INFANTRY, LIGHT_FOOTMEN -> Sfx.MARCH;
        };
    }

    private static Sfx chargeSfx(Animation.Cue cue) {
        UnitType type = cue.type();
        if (type == UnitType.HL) return Sfx.HIGHLAND_CHARGE;
        if (type != null && type.unitClass() == UnitClass.HORSEMEN) {
            return Sfx.CAVALRY_CHARGE;
        }
        if (type != null && type.unitClass() == UnitClass.CANNONS) {
            return Sfx.WAGON;
        }
        return Sfx.MARCH;
    }

    private static Sfx fireSfx(Animation.Cue cue) {
        UnitType type = cue.type();
        if (type != null && type.unitClass() == UnitClass.CANNONS) {
            return Sfx.CANNON;
        }
        return type == UnitType.LI || type == UnitType.EL
                ? Sfx.VOLLEY : Sfx.SKIRMISH;
    }

    /** Animation cue entry point; speed scales the cannon stagger. */
    void onCue(Animation.Cue cue, Animation.Speed speed) {
        Sfx sfx = sfxFor(cue);
        if (sfx == null) return;
        double cueGain = switch (cue.kind()) {
            case RETREAT, ESCAPE -> 0.7;
            case RALLY -> 0.55;
            default -> 1.0;
        };
        if (cue.kind() == Animation.Cue.Kind.CANNON) {
            // Three shots, staggered like the cannonballs: each new
            // shot starts before the previous has finished ringing.
            long interval = Math.round(Animation.Fire.CANNON_SHOT_INTERVAL_MS
                    * speed.durationFactor());
            for (int shot = 0; shot < 3; shot++) {
                long delay = shot * interval;
                threads.execute(() -> {
                    sleep(delay);
                    play(sfx, cueGain);
                });
            }
        } else {
            play(sfx, cueGain);
        }
    }

    /** New game turn (and game start): the drumroll. */
    void newTurn() {
        play(Sfx.DRUMROLL, 1.0);
    }

    private static void sleep(long millis) {
        if (millis <= 0) return;
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Plays one effect overlapped; never blocks the caller. */
    void play(Sfx sfx, double cueGain) {
        double level = volume.level();
        Clip clip = clips.get(sfx);
        if (level <= 0 || clip == null) return;
        double gain = Math.min(1.0, level * sfx.gain * cueGain);
        threads.execute(() -> playBlocking(clip, gain, sfx.maxMillis));
    }

    private static void playBlocking(Clip clip, double gain, long maxMillis) {
        AudioFormat format = clip.format();
        int frameSize = format.getFrameSize();
        long maxFrames = (long) (format.getSampleRate() * maxMillis / 1000.0);
        int bytes = (int) Math.min(clip.pcm().length, maxFrames * frameSize);
        bytes -= bytes % frameSize;
        if (bytes <= 0) return;
        byte[] scaled = scale(clip.pcm(), bytes, gain,
                (int) (format.getSampleRate() * 0.15) * frameSize);
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
        try (SourceDataLine line =
                     (SourceDataLine) AudioSystem.getLine(info)) {
            line.open(format);
            line.start();
            line.write(scaled, 0, scaled.length);
            line.drain();
        } catch (Exception e) {
            // No audio device (headless, CI): silence is fine.
        }
    }

    /** Applies gain and a fade-out over the last fadeBytes. */
    static byte[] scale(byte[] pcm, int bytes, double gain, int fadeBytes) {
        byte[] out = new byte[bytes];
        int fadeStart = Math.max(0, bytes - fadeBytes);
        for (int i = 0; i + 1 < bytes; i += 2) {
            int sample = (pcm[i] & 0xff) | (pcm[i + 1] << 8);
            double factor = gain;
            if (i >= fadeStart && fadeBytes > 0) {
                factor *= 1.0 - (double) (i - fadeStart) / fadeBytes;
            }
            int scaledSample = (int) Math.round(sample * factor);
            scaledSample = Math.max(-32768, Math.min(32767, scaledSample));
            out[i] = (byte) (scaledSample & 0xff);
            out[i + 1] = (byte) ((scaledSample >> 8) & 0xff);
        }
        return out;
    }
}
