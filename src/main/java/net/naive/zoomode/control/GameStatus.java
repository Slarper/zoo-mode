package net.naive.zoomode.control;

/**
 * Immutable, Minecraft-independent snapshot of the controllable client.
 *
 * <p>The HTTP layer serializes this explicitly, so changes here are API changes.
 * The status surface intentionally carries a few observability counters so the
 * verification harness can prove that the client is ticking, that the world is
 * advancing, and that the local-input lock is consuming input, all without
 * injecting OS input.
 */
public record GameStatus(
        boolean ready,
        String state,
        boolean modeEnabled,
        InputLockInfo inputLock,
        String minecraftVersion,
        boolean singleplayer,
        WorldInfo world,
        PlayerInfo player,
        Telemetry telemetry,
        int fps
) {
    public static final String STATE_STARTING = "starting";
    public static final String STATE_MENU = "menu";
    public static final String STATE_IN_GAME = "in_game";

    public static GameStatus starting(boolean modeEnabled, InputLockInfo inputLock, Telemetry telemetry) {
        return new GameStatus(false, STATE_STARTING, modeEnabled, inputLock, null, false,
                null, null, telemetry, 0);
    }

    public static GameStatus menu(
            boolean modeEnabled,
            InputLockInfo inputLock,
            String minecraftVersion,
            boolean singleplayer,
            WorldInfo world,
            Telemetry telemetry,
            int fps
    ) {
        return new GameStatus(false, STATE_MENU, modeEnabled, inputLock, minecraftVersion, singleplayer,
                world, null, telemetry, fps);
    }

    public static GameStatus inGame(
            boolean modeEnabled,
            InputLockInfo inputLock,
            String minecraftVersion,
            boolean singleplayer,
            WorldInfo world,
            PlayerInfo player,
            Telemetry telemetry,
            int fps
    ) {
        return new GameStatus(true, STATE_IN_GAME, modeEnabled, inputLock, minecraftVersion, singleplayer,
                world, player, telemetry, fps);
    }

    /**
     * Applied local-input-lock state and its diagnostic counters. The counters
     * come from the input-lock module through {@link ControlObservability}; they
     * are zero when the lock has not reported them yet.
     */
    public record InputLockInfo(
            boolean locked,
            long lockTransitions,
            long unlockTransitions,
            long suppressedKeyPresses,
            long suppressedKeyReleases,
            long suppressedCharacterInputs,
            long suppressedMouseButtons,
            long suppressedMouseMoves,
            long suppressedMouseScrolls,
            long suppressedFileDrops,
            long suppressedScreenOpenings,
            long suppressedPauseTransitions
    ) {
        public static final InputLockInfo ZERO = new InputLockInfo(
                false, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
    }

    /**
     * Save identity and monotonic world counters. Present from world load onward;
     * {@code serverTicks} is only available for an integrated (singleplayer) server.
     */
    public record WorldInfo(String id, String name, Long serverTicks, Long worldTime) {
    }

    /**
     * Client-side monotonic loop counters maintained by the control telemetry.
     */
    public record Telemetry(long clientTicks, long renderedFrames) {
        public static final Telemetry ZERO = new Telemetry(0L, 0L);
    }

    /**
     * The local player. Only present when {@link #ready()} is true.
     */
    public record PlayerInfo(
            String name,
            String uuid,
            String dimension,
            Position position,
            Rotation rotation,
            boolean onGround,
            float health,
            String gameMode,
            boolean canUseCommands
    ) {
    }

    public record Position(double x, double y, double z) {
    }

    /**
     * Minecraft's own angle convention: yaw is degrees around Y (0 = south, 90 = west),
     * pitch is degrees up/down (-90 = straight up).
     */
    public record Rotation(float yaw, float pitch) {
    }
}
