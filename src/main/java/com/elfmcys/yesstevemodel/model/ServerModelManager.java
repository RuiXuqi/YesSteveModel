package com.elfmcys.yesstevemodel.model;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.capability.AuthModelsCapability;
import com.elfmcys.yesstevemodel.capability.AuthModelsCapabilityProvider;
import com.elfmcys.yesstevemodel.capability.ModelInfoCapability;
import com.elfmcys.yesstevemodel.capability.ModelInfoCapabilityProvider;
import com.elfmcys.yesstevemodel.config.ServerConfig;
import com.elfmcys.yesstevemodel.core.CoreBuffer;
import com.elfmcys.yesstevemodel.core.CoreCrypt;
import com.elfmcys.yesstevemodel.core.format.BinaryModelReader;
import com.elfmcys.yesstevemodel.core.format.BinaryModelWriter;
import com.elfmcys.yesstevemodel.core.format.FolderModelReader;
import com.elfmcys.yesstevemodel.core.format.LegacyModelReader;
import com.elfmcys.yesstevemodel.core.format.ModelInfoFactory;
import com.elfmcys.yesstevemodel.core.format.RawYsmModel;
import com.elfmcys.yesstevemodel.info.ModelInfo;
import com.elfmcys.yesstevemodel.lib.cityhash.CityHash;
import com.elfmcys.yesstevemodel.lib.gagravarr.ogg.OggFile;
import com.elfmcys.yesstevemodel.lib.gagravarr.ogg.OggPacket;
import com.elfmcys.yesstevemodel.lib.gagravarr.ogg.OggPacketReader;
import com.elfmcys.yesstevemodel.lib.gagravarr.vorbis.VorbisFile;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.SyncAuthModels;
import com.elfmcys.yesstevemodel.network.message.SyncDataToClient;
import com.elfmcys.yesstevemodel.util.ModelIdUtil;
import com.elfmcys.yesstevemodel.util.ThreadTools;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import com.google.common.util.concurrent.RateLimiter;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.floats.FloatReferencePair;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.server.ServerLifecycleHooks;

import org.apache.commons.lang3.tuple.Pair;
import org.jetbrains.annotations.Nullable;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

// Native Access
public final class ServerModelManager {
    /**
     * 自定义模型所放置的文件夹
     * 为了统一，现在这些目录在 core 初始化时定义
     */
    // Native Access: core 初始化时写入
    public static Path CUSTOM;
    // Native Access: core 初始化时写入
    public static Path AUTH;

    /**
     * 内置模型解压到的文件夹
     */
    public static Path BUILT;
    /**
     * 导出模型的输出文件夹
     */
    public static Path EXPORT;
    /**
     * 模型与缓存的各内部目录
     */
    private static Path CACHE;
    private static Path CACHE_SERVER;
    private static Path CACHE_CLIENT;
    private static Path SERVER_INDEX_FILE;

    /**
     * 模型名称 -> 模型额外信息缓存
     * 可以方便的通过此缓存，来判断客户端发来的模型名称在不在服务端
     * 还可以获取其他服务端模型信息
     */
    private static Map<String, ServerModel> MODELS = Maps.newHashMap();
    private static IntOpenHashSet MODEL_HASH_SET = new IntOpenHashSet();
    /**
     * 放置授权模型名称
     */
    private static Set<String> AUTH_MODELS = Sets.newHashSet();
    /**
     * 首次重载是否完成
     */
    private static volatile boolean INIT = false;

    private static final Gson GSON = new Gson();
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /**
     * 服务器缓存密钥，持久化在 server_index 文件中
     */
    private static byte[] serverKey;

    /**
     * 当前正在进行同步任务的会话
     */
    private static final Map<UUID, ServerSyncSession> SYNC_SESSIONS = new ConcurrentHashMap<>();
    /**
     * 模型包信息
     */
    private static final Map<String, ServerPackData> PACKS = new ConcurrentHashMap<>();
    /**
     * 重载与同步各自只允许一个在进行
     */
    private static final AtomicBoolean RELOAD_RUNNING = new AtomicBoolean();
    /**
     * 同步任务的专用线程池，发送大包时会阻塞等待网络刷出
     */
    private static final ExecutorService SYNC_EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "YSM Sync Worker");
        thread.setDaemon(true);
        return thread;
    });
    /**
     * 客户端响应超时看护
     */
    private static final ScheduledExecutorService SYNC_WATCHDOG = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "YSM Sync Watchdog");
        thread.setDaemon(true);
        return thread;
    });

    public static Optional<ServerModel> getModel(String modelId) {
        return Optional.ofNullable(MODELS.get(modelId));
    }

    public static Map<String, ServerModel> getModels() {
        return MODELS;
    }

    public static Set<String> getAuthModels() {
        return AUTH_MODELS;
    }

    // 非阻塞
    @SuppressWarnings("resource")
    public static void syncModelsToPlayer(ServerPlayer player, @Nullable Consumer<SyncModelResult> completeCallback) {
        var server = ServerLifecycleHooks.getCurrentServer();
        server.execute(() -> {
            // 按距离从近到远排序
            var players = server.getPlayerList().getPlayers();
            var list = new ArrayList<FloatReferencePair<ServerPlayer>>();
            for (var onlinePlayer : players) {
                if (onlinePlayer.level().dimensionType() == player.level().dimensionType()) {
                    list.add(FloatReferencePair.of(onlinePlayer.distanceTo(player), onlinePlayer));
                }
            }
            list.sort((l, r) -> Float.compare(l.firstFloat(), r.firstFloat()));
            syncTaskEnqueue(new UUID[]{player.getUUID()}, new String[]{player.getGameProfile().getName()}, getSelectedModelIds(list.stream().map(it.unimi.dsi.fastutil.Pair::second).toList()), completeCallback);
        });
    }

    public static void exportModel(String modelId, @Nullable String extra, @Nullable Consumer<ExportModelResult> resultCallback) {
        ThreadTools.submit(() -> {
            try {
                ServerModel model = MODELS.get(modelId);
                if (model == null) {
                    if (resultCallback != null) {
                        resultCallback.accept(new ExportModelResult(false, Component.translatable("commands.yes_steve_model.export.not_exist", modelId), "", "", 0));
                    }
                    return;
                }

                long[] hashes = CoreCrypt.calculateModelHashes(model.info().hash(), serverKey);
                Path cacheFile = CACHE_SERVER.resolve(String.format("%016x%016x", hashes[0], hashes[1]));
                if (!Files.isRegularFile(cacheFile)) {
                    if (resultCallback != null) {
                        resultCallback.accept(new ExportModelResult(false, Component.translatable("error.yes_steve_model.missing_file", cacheFile), "", "", 0));
                    }
                    return;
                }

                CoreCrypt.CachePayload payload = CoreCrypt.readCache(Files.readAllBytes(cacheFile), serverKey);
                int coreDataLength;
                try (BinaryModelReader reader = new BinaryModelReader(payload.data(), payload.formatVersion())) {
                    reader.deserializeKeepOpen();
                    coreDataLength = reader.buffer().offset();
                }

                try (CoreBuffer out = CoreBuffer.create()) {
                    out.writeDword(payload.formatVersion());
                    out.raw().writeBytes(payload.data(), 0, coreDataLength);
                    out.writeVarInt(payload.formatVersion());
                    out.writeVarInt(1);

                    byte[] randBytes = new byte[8];
                    SECURE_RANDOM.nextBytes(randBytes);
                    StringBuilder sb = new StringBuilder(16);
                    for (byte b : randBytes) {
                        sb.append(String.format("%02x", b));
                    }
                    out.writeString(sb.toString());
                    out.writeVarLong(Instant.now().getEpochSecond());
                    out.writeString(extra != null ? extra : "");
                    out.writeVarInt(0);

                    byte[] encrypted = CoreCrypt.encryptYsmFile(out.toArray());
                    Path exportPath = EXPORT.resolve(modelId + ".ysm");
                    Files.createDirectories(exportPath.getParent());
                    Files.write(exportPath, encrypted);

                    if (resultCallback != null) {
                        resultCallback.accept(new ExportModelResult(true, null, "export/" + modelId + ".ysm", modelId + ".ysm", encrypted.length));
                    }
                }
            } catch (Throwable t) {
                YesSteveModel.LOGGER.error("Failed to export model {}", modelId, t);
                if (resultCallback != null) {
                    resultCallback.accept(new ExportModelResult(false, Component.translatable("commands.yes_steve_model.export.failure", ": " + t.getMessage()), "", "", 0));
                }
            }
        });
    }

    // 非阻塞
    // 如果有其它 reload 任务正在进行，将忽略本次重载并返回 false
    public static boolean reloadAndSync(@Nullable final Consumer<ReloadModelResult> reloadCompleteCallback, @Nullable final Consumer<SyncModelResult> syncCompleteCallback) {
        return reloadBegin((Consumer<ReloadModelResult>) result -> {
            if (reloadCompleteCallback != null) {
                reloadCompleteCallback.accept(result);
            }
            final MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server == null) {
                return;
            }
            server.execute(() -> {
                Collection<ServerPlayer> players = server.getPlayerList().getPlayers();
                for (var player : players) {
                    checkCapability(player);
                }
                UUID[] uuids = players.stream().filter(NetworkHandler::isPlayerChannelPresent).map(Entity::getUUID).toArray(UUID[]::new);
                String[] playerNames = players.stream().filter(NetworkHandler::isPlayerChannelPresent).map(p -> p.getGameProfile().getName()).toArray(String[]::new);
                String[] selectedModels = getSelectedModelIds(players);
                syncTaskEnqueue(uuids, playerNames, selectedModels, syncCompleteCallback);
            });
        });
    }

    private static String[] getSelectedModelIds(Collection<ServerPlayer> players) {
        return players.stream()
            .filter(NetworkHandler::isPlayerChannelPresent)
            .map(p -> p.getCapability(ModelInfoCapabilityProvider.MODEL_INFO_CAP)
                    .map(ModelInfoCapability::getModelId))
            .filter(Optional::isPresent)
            .map(Optional::get)
            .distinct()
            .toArray(String[]::new);
    }

    // 非阻塞
    private static boolean reloadBegin(@Nullable Object state) {
        if (!RELOAD_RUNNING.compareAndSet(false, true)) {
            return false;
        }
        ThreadTools.submit(() -> {
            try {
                reloadCommit(doReload(), state);
            } catch (Throwable t) {
                YesSteveModel.LOGGER.error("Failed to reload models", t);
                reloadCommit(new ReloadModelResult(false, Component.translatable("error.yes_steve_model.reload_failed"), null, null), state);
            } finally {
                RELOAD_RUNNING.set(false);
            }
        });
        return true;
    }

    // Native Access: 在 worker 线程上调用
    @SuppressWarnings("unused,unchecked")
    private static void reloadCommit(final ReloadModelResult result, @Nullable Object state) {
        final Consumer<ReloadModelResult> completeCallback = (Consumer<ReloadModelResult>) state;
        final MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        INIT = true;
        if (server != null) {
            server.execute(() -> {
                if (result.success()) {
                    var hashSet = new IntOpenHashSet(result.models().size());
                    for (var model : result.models().values()) {
                        hashSet.add(model.info().hashShort());
                    }
                    MODELS = result.models();
                    MODEL_HASH_SET = hashSet;
                    AUTH_MODELS = result.authModels();
                }
                if (completeCallback != null) {
                    ThreadTools.submit(() -> completeCallback.accept(result));
                }
            });
        } else {
            if (result.success()) {
                MODELS = result.models();
                AUTH_MODELS = result.authModels();
            }
            if (completeCallback != null) {
                completeCallback.accept(result);
            }
        }
    }

    private static void syncTaskEnqueue(UUID[] playerIds, String[] playerNames, String[] selectedModels, Object state) {
        if (playerIds.length == 0) {
            syncTaskComplete(new SyncModelResult(true, null, playerIds, Map.of()), state);
            return;
        }

        SyncTask task = new SyncTask(playerIds, playerNames, state);
        for (int i = 0; i < playerIds.length; i++) {
            ServerSyncSession session = new ServerSyncSession(task, playerIds[i], playerNames[i]);
            task.sessions.add(session);
            // 同一玩家已有进行中的会话时，以本次任务为准
            ServerSyncSession previous = SYNC_SESSIONS.put(playerIds[i], session);
            if (previous != null) {
                previous.invalidate();
            }
        }
        for (ServerSyncSession session : task.sessions) {
            SYNC_EXECUTOR.submit(() -> session.start(selectedModels));
        }
    }

    public static void syncTaskAbort(UUID playerId) {
        syncReceiveData(playerId, null);
    }

    public static void syncReceiveData(UUID playerId, ByteBuffer data) {
        if (data != null && !data.hasRemaining() && data.position() > 0) {
            data.flip();
        }
        if (data == null || !data.hasRemaining()) {
            ServerSyncSession session = SYNC_SESSIONS.remove(playerId);
            if (session != null) {
                session.abort(false);
            }
            return;
        }

        ServerSyncSession session = SYNC_SESSIONS.get(playerId);
        if (session == null) {
            return;
        }
        byte[] packet = new byte[data.remaining()];
        data.get(packet);
        SYNC_EXECUTOR.submit(() -> session.onData(packet));
    }

    private static Connection getPlayerConnection(UUID playerId) {
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            return null;
        }

        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null) {
            return null;
        }

        var conn = player.connection;
        if (!conn.isAcceptingMessages() || !conn.getClass().equals(ServerGamePacketListenerImpl.class)) {
            return null;
        }

        return conn.connection;
    }

    // Native Access: 在 worker 线程上调用
    @SuppressWarnings("unused")
    private static boolean syncSendData(UUID playerId, ByteBuffer data, TrafficContext ctx) {
        var conn = getPlayerConnection(playerId);
        if (conn != null) {
            return syncSendEncodedPacket(conn, NetworkHandler.CHANNEL.toVanillaPacket(new SyncDataToClient(data), NetworkDirection.PLAY_TO_CLIENT), ctx);
        }
        return false;
    }

    // Native Access: 在 worker 线程上调用
    @SuppressWarnings("unused")
    private static Object encodeSyncDataPacket(ByteBuffer data) {
        return NetworkHandler.CHANNEL.toVanillaPacket(new SyncDataToClient(data), NetworkDirection.PLAY_TO_CLIENT);
    }

    // Native Access: 在 worker 线程上调用
    @SuppressWarnings("unused")
    private static boolean syncSendEncodedPacket(UUID playerId, Object packet, TrafficContext ctx) {
        var conn = getPlayerConnection(playerId);
        if (conn != null) {
            return syncSendEncodedPacket(conn, packet, ctx);
        }
        return false;
    }

    private static boolean syncSendEncodedPacket(Connection conn, Object packet, TrafficContext ctx) {
        if (!ctx.init) {
            ctx.init = true;
            ctx.highWaterMark = conn.channel().unsafe().outboundBuffer().totalPendingWriteBytes() + 64 * 1024;
        }

        final AtomicInteger status = new AtomicInteger(0);
        while (conn.isConnected()) {
            if (conn.channel().unsafe().outboundBuffer().size() > ctx.highWaterMark) {
                if (!ThreadTools.safeSleep(10)) {
                    return false;
                }
                continue;
            }

            // 尝试发送
            try {
                conn.send((Packet<?>) packet, new PacketSendListener() {
                    @Override
                    public void onSuccess() {
                        status.set(1);
                        PacketSendListener.super.onSuccess();
                    }

                    @Override
                    public @Nullable Packet<?> onFailure() {
                        status.set(-1);
                        return null;
                    }
                });
            } catch (Throwable e) {
                e.printStackTrace();
                return false;
            }
            // 等待发送结束
            while (status.get() == 0) {
                if (!ThreadTools.safeSleep(5)) {
                    return false;
                }
            }
            // 发送成功返回
            if (status.get() == 1) {
                return true;
            }
            // 发送失败重试
            if (!ThreadTools.safeSleep(100)) {
                return false;
            }
            status.set(0);
        }

        return false;
    }

    public static Pair<String, String> getDefaultModelAndTexture() {
        var modelId = ServerConfig.DEFAULT_MODEL_ID.get();
        var textureName = ServerConfig.DEFAULT_MODEL_TEXTURE.get();
        if (textureName.toLowerCase().endsWith(".png") && textureName.length() > 4) {
            textureName = textureName.substring(0, textureName.length() - 4);
        }

        if (!INIT) {
            return Pair.of(modelId, textureName);
        }

        var model = MODELS.get(modelId);
        if (model == null) {
            return Pair.of(ModelIdUtil.DEFAULT_MODEL_ID, ModelIdUtil.DEFAULT_TEXTURE_NAME);
        }

        if (!model.playerModel().textures().contains(textureName)) {
            if (model.playerModel().textures().contains(model.info().properties().defaultTexture())) {
                textureName = model.info().properties().defaultTexture();
            } else {
                textureName = model.playerModel().textures().get(0);
            }
        }

        return Pair.of(modelId, textureName);
    }

    // Native Access: 在 worker 线程上调用
    @SuppressWarnings("unused,unchecked")
    private static void syncTaskComplete(final SyncModelResult result, final @Nullable Object state) {
        final Consumer<SyncModelResult> completeCallback = (Consumer<SyncModelResult>) state;
        if (completeCallback != null) {
            completeCallback.accept(result);
        }
    }

    public static void checkCapability(ServerPlayer player) {
        if (!MODELS.isEmpty()) {
            player.getCapability(ModelInfoCapabilityProvider.MODEL_INFO_CAP).ifPresent(modelIdCap -> {
                player.getCapability(AuthModelsCapabilityProvider.AUTH_MODELS_CAP).ifPresent(authModelCap -> {
                    if (authModelCap.getAuthModels().removeIf(authModel -> !MODELS.containsKey(authModel) || !AUTH_MODELS.contains(authModel))) {
                        NetworkHandler.sendToClientPlayer(new SyncAuthModels(authModelCap.getAuthModels()), player);
                    }

                    String modelId = modelIdCap.getModelId();
                    if (!ServerModelManager.getModels().containsKey(modelId)
                            || (AUTH_MODELS.contains(modelId) && !authModelCap.containModel(modelIdCap.getModelId()))
                            || !MODELS.get(modelId).playerModel().textures().contains(modelIdCap.getSelectTexture())) {
                        modelIdCap.setDefault();
                    }

                    modelIdCap.trimRoamingStorage(MODEL_HASH_SET);
                });
            });
        }
    }

    // Native Access
    private static class TrafficContext {
        public long highWaterMark;
        public boolean init = false;

        // Native Access
        private TrafficContext() {
        }
    }

    // ==================== core 初始化 ====================

    /**
     * core 公共初始化：定义并创建各模型目录
     */
    public static void initCore() throws IOException {
        Path folder = FMLPaths.CONFIGDIR.get().resolve(YesSteveModel.MOD_ID);
        CUSTOM = folder.resolve("custom");
        AUTH = folder.resolve("auth");
        BUILT = folder.resolve("builtin");
        EXPORT = folder.resolve("export");
        CACHE = folder.resolve("cache");
        CACHE_SERVER = CACHE.resolve("server");
        CACHE_CLIENT = CACHE.resolve("client");
        SERVER_INDEX_FILE = CACHE.resolve("server_index");

        Files.createDirectories(CUSTOM);
        Files.createDirectories(AUTH);
        Files.createDirectories(EXPORT);
        Files.createDirectories(CACHE_SERVER);
        Files.createDirectories(CACHE_CLIENT);

        loadServerKey();
    }

    public static Path getClientCacheDir() {
        return CACHE_CLIENT;
    }

    /**
     * 关闭 core 的线程池
     */
    public static void shutdownCore() {
        SYNC_EXECUTOR.shutdown();
        SYNC_WATCHDOG.shutdown();
    }

    /**
     * 服务器缓存密钥持久化在 server_index 文件中，丢失或损坏时重新生成
     */
    private static void loadServerKey() throws IOException {
        if (Files.isRegularFile(SERVER_INDEX_FILE)) {
            try {
                JsonObject json = JsonParser.parseString(Files.readString(SERVER_INDEX_FILE, StandardCharsets.UTF_8)).getAsJsonObject();
                if (json.has("server_key") && json.get("server_key").isJsonPrimitive()) {
                    byte[] key = Base64.getDecoder().decode(json.get("server_key").getAsString());
                    if (key.length == 56) {
                        serverKey = key;
                        return;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        byte[] key = new byte[56];
        SECURE_RANDOM.nextBytes(key);
        serverKey = key;
        JsonObject json = new JsonObject();
        json.addProperty("server_key", Base64.getEncoder().encodeToString(key));
        Files.createDirectories(CACHE);
        Files.writeString(SERVER_INDEX_FILE, json.toString(), StandardCharsets.UTF_8);
    }

    // ==================== 模型加载 ====================

    private static ReloadModelResult doReload() {
        long begin = System.currentTimeMillis();
        try {
            extractBuiltinModels();

            Map<String, ServerModel> loadedModels = new ConcurrentHashMap<>();
            Set<String> authIds = ConcurrentHashMap.newKeySet();
            Set<String> validCacheFiles = ConcurrentHashMap.newKeySet();
            PACKS.clear();

            int acceptSoundFx = ServerConfig.ACCEPT_SOUND_FX.get();
            ForkJoinPool pool = createLoadPool();
            try {
                pool.submit(() -> {
                    scanSource(BUILT, false, loadedModels, authIds, validCacheFiles, acceptSoundFx);
                    scanSource(CUSTOM, false, loadedModels, authIds, validCacheFiles, acceptSoundFx);
                    scanSource(AUTH, true, loadedModels, authIds, validCacheFiles, acceptSoundFx);
                }).get();
            } finally {
                pool.shutdown();
            }

            // 清理已失效的缓存文件
            try (Stream<Path> stream = Files.list(CACHE_SERVER)) {
                stream.forEach(file -> {
                    if (!validCacheFiles.contains(file.getFileName().toString())) {
                        try {
                            Files.deleteIfExists(file);
                        } catch (Exception ignored) {
                        }
                    }
                });
            }

            Map<String, ServerModel> orderedModels = new LinkedHashMap<>();
            loadedModels.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> orderedModels.put(entry.getKey(), entry.getValue()));

            YesSteveModel.LOGGER.info("Loaded {} models in {}ms", orderedModels.size(), System.currentTimeMillis() - begin);
            return new ReloadModelResult(true, null, orderedModels, authIds.toArray(new String[0]));
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error("Failed to reload models", t);
            return new ReloadModelResult(false, Component.translatable("error.yes_steve_model.reload_failed"), null, null);
        }
    }

    private static ForkJoinPool createLoadPool() {
        int threads = ServerConfig.THREAD_COUNT.get();
        if (threads <= 0) {
            threads = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
        }
        AtomicInteger index = new AtomicInteger();
        return new ForkJoinPool(threads, pool -> {
            ForkJoinWorkerThread thread = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
            thread.setName("YSM Model Loader #" + index.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        }, null, true);
    }

    /**
     * 内置模型从 jar 内提取到本地，开发环境下直接读取 EMBEDDED_MODEL_PATH 指向的目录
     */
    private static void extractBuiltinModels() {
        try {
            String embeddedPath = System.getenv("EMBEDDED_MODEL_PATH");
            Path sourceRoot;
            if (embeddedPath != null && !embeddedPath.isBlank()) {
                sourceRoot = Path.of(embeddedPath);
            } else {
                var modFile = ModList.get().getModFileById(YesSteveModel.MOD_ID);
                if (modFile == null) {
                    return;
                }
                sourceRoot = modFile.getFile().findResource("assets", YesSteveModel.MOD_ID, "builtin");
            }
            if (sourceRoot == null || !Files.isDirectory(sourceRoot)) {
                return;
            }

            Set<String> sourcePaths = new HashSet<>();
            try (Stream<Path> walker = Files.walk(sourceRoot)) {
                walker.forEach(src -> {
                    try {
                        Path relative = sourceRoot.relativize(src);
                        sourcePaths.add(relative.toString().replace('\\', '/'));
                        Path dest = BUILT.resolve(relative.toString());
                        if (Files.isDirectory(src)) {
                            Files.createDirectories(dest);
                        } else {
                            Files.createDirectories(dest.getParent());
                            boolean unchanged = Files.isRegularFile(dest)
                                                && Files.size(src) == Files.size(dest)
                                                && Files.getLastModifiedTime(src).toMillis() == Files.getLastModifiedTime(dest).toMillis();
                            if (!unchanged) {
                                var modified = Files.getLastModifiedTime(src);
                                Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING);
                                try {
                                    Files.setLastModifiedTime(dest, modified);
                                } catch (IOException ignored) {
                                }
                            }
                        }
                    } catch (IOException e) {
                        YesSteveModel.LOGGER.warn("Failed to extract builtin: {}", src.getFileName(), e);
                    }
                });
            }
            try (Stream<Path> walker = Files.walk(BUILT)) {
                walker.sorted(Comparator.reverseOrder()).forEach(dest -> {
                    if (dest.equals(BUILT) || dest.equals(BUILT.resolve("notice.txt"))) {
                        return;
                    }
                    String relative = BUILT.relativize(dest).toString().replace('\\', '/');
                    if (!sourcePaths.contains(relative)) {
                        try {
                            Files.deleteIfExists(dest);
                        } catch (IOException e) {
                            YesSteveModel.LOGGER.warn("Failed to remove stale builtin: {}", dest, e);
                        }
                    }
                });
            }
            Files.writeString(BUILT.resolve("notice.txt"),
                    "This directory is cleared every time the game starts!\n该目录会在每次游戏启动时清空！\n", StandardCharsets.UTF_8);
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error("Failed to extract builtin models", t);
        }
    }

    private static void scanSource(Path baseDir, boolean isAuth, Map<String, ServerModel> loaded, Set<String> authIds, Set<String> validCaches, int acceptSoundFx) {
        if (baseDir == null || !Files.isDirectory(baseDir)) {
            return;
        }
        scanPacks(baseDir, "");

        List<Path> modelFolders = new ArrayList<>();
        List<Path> ysmFiles = new ArrayList<>();
        List<Path> zipFiles = new ArrayList<>();
        try {
            Files.walkFileTree(baseDir, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (dir.equals(baseDir)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (FolderModelReader.isModelFolder(dir)) {
                        modelFolders.add(dir);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (name.endsWith(".ysm")) {
                        ysmFiles.add(file);
                    } else if (name.endsWith(".zip")) {
                        zipFiles.add(file);
                    } else if (name.endsWith(".7z")) {
                        YesSteveModel.LOGGER.warn("7z archive is unsupported: {}", file);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    YesSteveModel.LOGGER.warn("Failed to visit: {}", file, exc);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            YesSteveModel.LOGGER.error("Failed to walk directory tree: {}", baseDir, e);
            return;
        }

        modelFolders.parallelStream().forEach(dir -> processModelFolder(dir, baseDir, "", loaded, authIds, validCaches, isAuth, acceptSoundFx));
        ysmFiles.parallelStream().forEach(file -> processYsmFile(file, baseDir, "", loaded, authIds, validCaches, isAuth, acceptSoundFx));
        zipFiles.parallelStream().forEach(file -> processZip(file, baseDir, "", loaded, authIds, validCaches, isAuth, acceptSoundFx));
    }

    private static void processModelFolder(Path dir, Path searchRoot, String prefix, Map<String, ServerModel> loaded, Set<String> authIds, Set<String> validCaches, boolean isAuth, int acceptSoundFx) {
        try {
            String modelId = prefix + searchRoot.relativize(dir).toString().replace('\\', '/');
            RawYsmModel raw = null;
            try (FolderModelReader reader = new FolderModelReader(dir)) {
                raw = reader.deserialize();
            } catch (Throwable t) {
                YesSteveModel.LOGGER.error("Failed to load model at: {}", dir, t);
            }
            if (raw != null) {
                registerParsedModel(modelId, raw, isAuth, validCaches, acceptSoundFx, loaded, authIds);
            }
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error("Error processing model folder: {}", dir, t);
        }
    }

    private static void processYsmFile(Path file, Path searchRoot, String prefix, Map<String, ServerModel> loaded, Set<String> authIds, Set<String> validCaches, boolean isAuth, int acceptSoundFx) {
        try {
            String modelId = prefix + searchRoot.relativize(file).toString().replace('\\', '/');
            byte[] raw = Files.readAllBytes(file);
            int cryptoVersion = LegacyModelReader.getCryptoVersion(raw);
            RawYsmModel rawModel = null;
            if (cryptoVersion == 1 || cryptoVersion == 2) {
                Map<String, byte[]> input = LegacyModelReader.decryptToMemoryFiles(raw);
                try (FolderModelReader reader = new FolderModelReader(input)) {
                    rawModel = reader.deserialize();
                }
            } else if (cryptoVersion == 3) {
                byte[] decrypted = CoreCrypt.decryptYsmFile(raw);
                try (BinaryModelReader reader = new BinaryModelReader(decrypted)) {
                    rawModel = reader.deserializeKeepOpen();
                    reader.parseFooter(rawModel);
                }
            } else {
                YesSteveModel.LOGGER.warn("Failed to load model (unknown crypto version): {}", file);
            }
            if (rawModel != null) {
                registerParsedModel(modelId, rawModel, isAuth, validCaches, acceptSoundFx, loaded, authIds);
            }
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error("Failed to load binary model at: {}", file, t);
        }
    }

    private static void processZip(Path zipFile, Path baseDir, String prefix, Map<String, ServerModel> loaded, Set<String> authIds, Set<String> validCaches, boolean isAuth, int acceptSoundFx) {
        String zipName = zipFile.getFileName().toString();
        String zipBaseName = zipName.substring(0, zipName.length() - 4);
        Path parent = zipFile.getParent();
        String zipPrefix = parent != null ? baseDir.relativize(parent).toString().replace('\\', '/') : "";
        if (!zipPrefix.isEmpty() && !zipPrefix.endsWith("/")) {
            zipPrefix += "/";
        }
        try {
            URI uri = URI.create("jar:" + zipFile.toUri());
            try (FileSystem fs = FileSystems.newFileSystem(uri, Collections.emptyMap())) {
                Path root = fs.getPath("/");
                if (FolderModelReader.isModelFolder(root)) {
                    String modelId = zipPrefix + zipBaseName;
                    RawYsmModel raw = null;
                    try (FolderModelReader reader = new FolderModelReader(root)) {
                        raw = reader.deserialize();
                    } catch (Throwable t) {
                        YesSteveModel.LOGGER.error("Failed to load model in zip: {}", zipFile, t);
                    }
                    if (raw != null) {
                        registerParsedModel(modelId, raw, isAuth, validCaches, acceptSoundFx, loaded, authIds);
                    }
                    return;
                }

                scanPacks(root, zipPrefix);

                List<Path> modelFolders = new ArrayList<>();
                List<Path> ysmFiles = new ArrayList<>();
                String finalZipPrefix = zipPrefix;
                Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (dir.equals(root)) {
                            return FileVisitResult.CONTINUE;
                        }
                        if (FolderModelReader.isModelFolder(dir)) {
                            modelFolders.add(dir);
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".ysm")) {
                            ysmFiles.add(file);
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
                for (Path dir : modelFolders) {
                    processModelFolder(dir, root, finalZipPrefix, loaded, authIds, validCaches, isAuth, acceptSoundFx);
                }
                for (Path file : ysmFiles) {
                    processYsmFile(file, root, finalZipPrefix, loaded, authIds, validCaches, isAuth, acceptSoundFx);
                }
            }
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error("Failed to scan zip model source: {}", zipFile, t);
        }
    }

    private static void registerParsedModel(String modelId, @Nullable RawYsmModel raw, boolean isAuth, Set<String> validCaches, int acceptSoundFx, Map<String, ServerModel> loaded, Set<String> authIds) {
        if (raw == null || raw.mainEntity.mainModel == null) {
            YesSteveModel.LOGGER.warn("Failed to load model: {}", modelId);
            return;
        }
        ServerModel data = processAndCacheModel(modelId, raw, isAuth, validCaches, acceptSoundFx);
        if (data == null) {
            return;
        }
        loaded.put(modelId, data);
        if (isAuth) {
            authIds.add(modelId);
        }
    }

    /**
     * 将模型序列化并以服务器缓存密钥加密落盘，供同步下发使用
     */
    @Nullable
    private static ServerModel processAndCacheModel(String modelId, RawYsmModel model, boolean isAuth, Set<String> validCacheFiles, int acceptSoundFx) {
        String sha256 = model.properties.sha256;
        if (sha256 == null || sha256.isEmpty()) {
            return null;
        }
        try {
            long[] hashes = CoreCrypt.calculateModelHashes(sha256, serverKey);
            String cacheFileName = String.format("%016x%016x", hashes[0], hashes[1]);
            Path cacheFile = CACHE_SERVER.resolve(cacheFileName);
            Files.createDirectories(CACHE_SERVER);

            // 模型内容没有变化时复用已有缓存
            boolean needsUpdate = true;
            if (Files.isRegularFile(cacheFile)) {
                byte[] existingData = Files.readAllBytes(cacheFile);
                if (CoreCrypt.verifyServerCache(existingData, hashes[0], hashes[1])) {
                    needsUpdate = false;
                }
            }
            if (needsUpdate) {
                filterSounds(model, acceptSoundFx);
                byte[] encryptedCache;
                try (CoreBuffer serialized = BinaryModelWriter.serialize(model, 32, true)) {
                    encryptedCache = CoreCrypt.encryptServerCache(serialized.toArray(), serverKey, hashes[0], hashes[1]);
                }
                Files.write(cacheFile, encryptedCache);
            }
            validCacheFiles.add(cacheFileName);
            return buildServerModel(modelId, model, isAuth);
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error("Failed to process and cache model: {}", modelId, t);
            return null;
        }
    }

    private static ServerModel buildServerModel(String modelId, RawYsmModel raw, boolean isAuth) {
        Map<String, String[]> animations = new LinkedHashMap<>();
        for (Map.Entry<String, RawYsmModel.RawAnimationFile> entry : raw.mainEntity.animationFiles.entrySet()) {
            animations.put(entry.getKey(), entry.getValue().animations.keySet().toArray(new String[0]));
        }
        String[] textures = raw.mainEntity.textures.keySet().toArray(new String[0]);
        ServerPlayerModel playerModel = new ServerPlayerModel(animations, textures);

        Object[] projectiles = raw.projectiles.stream().map(sub -> sub.matchIds != null ? sub.matchIds : new String[0]).toArray();
        Object[] vehicles = raw.vehicles.stream().map(sub -> sub.matchIds != null ? sub.matchIds : new String[0]).toArray();

        ModelInfo info = ModelInfoFactory.buildModelInfo(raw);
        return new ServerModel(modelId, playerModel, projectiles, vehicles, info, ModelIdUtil.DEFAULT_MODEL_ID.equals(modelId), isAuth);
    }

    /**
     * 按配置过滤音效，减小同步体积
     */
    private static void filterSounds(RawYsmModel model, int acceptSoundFx) {
        if (acceptSoundFx == 0 || model.soundFiles.isEmpty()) {
            return;
        }
        if (acceptSoundFx == 2) {
            model.soundFiles.clear();
            return;
        }
        // 仅保留短音效（短于 4 秒且小于 40KB）
        model.soundFiles.values().removeIf(file -> {
            if (file.data == null || file.data.length >= 40 * 1024) {
                return true;
            }
            long[] info = readOggInfo(file.data);
            if (info == null) {
                return false;
            }
            return info[1] / Math.max(1, info[0]) >= 4;
        });
    }

    /**
     * 读取 Ogg 音频的采样率与总采样数，Opus 的输出采样率固定为 48kHz
     */
    @Nullable
    private static long[] readOggInfo(byte[] data) {
        try {
            OggFile oggFile = new OggFile(new ByteArrayInputStream(data));
            String header = new String(data, 0, Math.min(data.length, 100), StandardCharsets.US_ASCII);
            long rate = 48000;
            if (!header.contains("OpusHead")) {
                rate = new VorbisFile(oggFile).getInfo().getRate();
            }
            long durationSamples = 0;
            OggPacketReader reader = oggFile.getPacketReader();
            OggPacket packet = reader.getNextPacket();
            while (packet != null) {
                if (packet.getGranulePosition() > 0) {
                    durationSamples = packet.getGranulePosition();
                }
                packet = reader.getNextPacket();
            }
            return new long[]{rate, durationSamples};
        } catch (Throwable t) {
            return null;
        }
    }

    private static void scanPacks(Path searchRoot, String prefix) {
        if (searchRoot == null || !Files.isDirectory(searchRoot)) {
            return;
        }
        try (var stream = Files.walk(searchRoot, 1, FileVisitOption.FOLLOW_LINKS)) {
            stream.filter(Files::isDirectory).forEach(path -> {
                if (path.equals(searchRoot)) {
                    return;
                }
                Path packJson = path.resolve("ysm-pack.json");
                if (Files.isRegularFile(packJson)) {
                    try {
                        ServerPackData packData = new ServerPackData();
                        String rel = searchRoot.relativize(path).toString().replace('\\', '/');
                        packData.folderPath = prefix + rel + (rel.endsWith("/") ? "" : "/");

                        JsonObject json = JsonParser.parseString(Files.readString(packJson, StandardCharsets.UTF_8)).getAsJsonObject();
                        if (json.has("name")) {
                            packData.name = json.get("name").getAsString();
                        }
                        if (json.has("description")) {
                            packData.description = json.get("description").getAsString();
                        }
                        if (json.has("lang") && json.get("lang").isJsonObject()) {
                            packData.lang = new HashMap<>();
                            for (var langEntry : json.getAsJsonObject("lang").entrySet()) {
                                if (langEntry.getValue().isJsonObject()) {
                                    Map<String, String> translations = new HashMap<>();
                                    for (var transEntry : langEntry.getValue().getAsJsonObject().entrySet()) {
                                        translations.put(transEntry.getKey(), transEntry.getValue().getAsString());
                                    }
                                    packData.lang.put(langEntry.getKey(), translations);
                                }
                            }
                        }

                        Path packPng = path.resolve("ysm-pack.png");
                        if (Files.isRegularFile(packPng)) {
                            byte[] data = Files.readAllBytes(packPng);
                            int[] dims = getPngDimensions(data);
                            packData.iconData = data;
                            packData.iconWidth = dims[0];
                            packData.iconHeight = dims[1];
                            packData.iconFormat = 2;
                        }
                        PACKS.put(packData.folderPath, packData);
                    } catch (Exception e) {
                        YesSteveModel.LOGGER.error("Failed to load pack metadata: {}", packJson, e);
                    }
                }
            });
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("Failed to walk directory for packs: {}", searchRoot, e);
        }
    }

    private static int[] getPngDimensions(byte[] data) {
        if (data == null || data.length < 24
            || (data[0] & 0xFF) != 0x89 || data[1] != 0x50 || data[2] != 0x4E || data[3] != 0x47) {
            return new int[]{0, 0};
        }
        int width = ((data[16] & 0xFF) << 24) | ((data[17] & 0xFF) << 16) | ((data[18] & 0xFF) << 8) | (data[19] & 0xFF);
        int height = ((data[20] & 0xFF) << 24) | ((data[21] & 0xFF) << 16) | ((data[22] & 0xFF) << 8) | (data[23] & 0xFF);
        return new int[]{width, height};
    }

    // ==================== 模型同步 ====================

    /**
     * 客户端缓存密钥由服务器按玩家派生，同一玩家跨会话保持不变
     */
    private static byte[] deriveClientKey(UUID playerId) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            digest.update(serverKey);
            digest.update(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                    .putLong(playerId.getMostSignificantBits())
                    .putLong(playerId.getLeastSignificantBits())
                    .array());
            return Arrays.copyOf(digest.digest(), 56);
        } catch (Exception e) {
            byte[] key = new byte[56];
            SECURE_RANDOM.nextBytes(key);
            return key;
        }
    }

    private static List<ServerModel> buildAllowedModels(UUID playerId, String[] selectedModels) {
        Set<String> playerAuthModels = null;
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player != null) {
                playerAuthModels = player.getCapability(AuthModelsCapabilityProvider.AUTH_MODELS_CAP)
                        .map(AuthModelsCapability::getAuthModels)
                        .orElse(null);
            }
        }

        Set<String> allowedIds = new LinkedHashSet<>();
        for (ServerModel model : MODELS.values()) {
            if (!model.isNeedAuth() || (playerAuthModels != null && playerAuthModels.contains(model.name()))) {
                allowedIds.add(model.name());
            }
        }

        // 默认模型最优先，其次是附近玩家正在使用的模型
        Set<String> orderedIds = new LinkedHashSet<>();
        if (allowedIds.contains(ModelIdUtil.DEFAULT_MODEL_ID)) {
            orderedIds.add(ModelIdUtil.DEFAULT_MODEL_ID);
        }
        for (String selected : selectedModels) {
            if (allowedIds.contains(selected)) {
                orderedIds.add(selected);
            }
        }
        orderedIds.addAll(allowedIds);

        List<ServerModel> ordered = new ArrayList<>(orderedIds.size());
        for (String id : orderedIds) {
            ordered.add(MODELS.get(id));
        }
        return ordered;
    }

    private static RateLimiter createBandwidthLimiter() {
        int mbps = ServerConfig.BANDWIDTH_LIMIT.get();
        return RateLimiter.create(Math.max(1.0, mbps * 131072.0));
    }

    private static int getSyncTimeoutSeconds() {
        int timeout = ServerConfig.CLIENT_SYNC_TIMEOUT.get();
        return timeout > 10 ? timeout : 60;
    }

    private static void sendCatalogPacket(ServerSyncSession session) throws IOException {
        int garbageLen = 16 + SECURE_RANDOM.nextInt(48);
        byte[] garbage = new byte[garbageLen];
        SECURE_RANDOM.nextBytes(garbage);

        try (CoreBuffer out = CoreBuffer.create()) {
            out.writeGarbageHeader(garbageLen, garbage);
            out.writeVarInt(3);
            // 客户端按此值区分不同服务器的缓存目录
            out.writeVarLong(CityHash.hash64(serverKey));
            out.raw().writeBytes(serverKey);
            out.raw().writeBytes(session.clientKey);

            out.writeVarInt(session.allowedModels.size());
            for (ServerModel model : session.allowedModels) {
                long[] hashes = CoreCrypt.calculateModelHashes(model.info().hash(), serverKey);
                out.writeVarLong(hashes[0]);
                out.writeVarLong(hashes[1]);
                out.writeString(model.name());
                out.writeVarInt(model.isNeedAuth() ? 1 : 0);
                boolean customSkinModel = "misc/2_steve".equals(model.name()) || "misc/1_alex".equals(model.name());
                out.writeVarInt(customSkinModel ? 1 : 0);
                out.writeVarInt(32);
            }

            out.writeVarInt(PACKS.size());
            for (ServerPackData pack : PACKS.values()) {
                out.writeString(pack.folderPath);
                if (pack.iconData != null) {
                    out.writeVarInt(1);
                    out.writeByteArray(pack.iconData);
                    out.writeVarInt(pack.iconWidth);
                    out.writeVarInt(pack.iconHeight);
                    out.writeVarInt(pack.iconFormat);
                    out.writeVarInt(1);
                } else {
                    out.writeVarInt(0);
                }
                if (pack.name != null || pack.description != null) {
                    out.writeVarInt(1);
                    out.writeString(pack.name != null ? pack.name : "");
                    out.writeString(pack.description != null ? pack.description : "");
                } else {
                    out.writeVarInt(0);
                }
                if (pack.lang != null && !pack.lang.isEmpty()) {
                    out.writeVarInt(pack.lang.size());
                    for (var langEntry : pack.lang.entrySet()) {
                        out.writeString(langEntry.getKey());
                        out.writeVarInt(langEntry.getValue().size());
                        for (var kv : langEntry.getValue().entrySet()) {
                            out.writeString(kv.getKey());
                            out.writeString(kv.getValue());
                        }
                    }
                } else {
                    out.writeVarInt(0);
                }
            }
            out.writeVarInt(0);

            CoreCrypt.EncryptedPacket packet = CoreCrypt.encryptPacket(out.toArray(), session.clientNextKey, false);
            if (!syncSendData(session.playerId, ByteBuffer.wrap(packet.data()), session.traffic)) {
                throw new IOException("Failed to send catalog packet");
            }
        }
    }

    private static void sendModelChunks(ServerSyncSession session, List<long[]> requestedHashes) {
        RateLimiter limiter = createBandwidthLimiter();
        try {
            for (long[] hashes : requestedHashes) {
                if (!session.isValid()) {
                    return;
                }
                String fileName = String.format("%016x%016x", hashes[0], hashes[1]);
                Path file = CACHE_SERVER.resolve(fileName);
                if (!Files.isRegularFile(file)) {
                    YesSteveModel.LOGGER.warn("Model cache file {} is missing", fileName);
                    continue;
                }
                byte[] fileData = Files.readAllBytes(file);
                int totalSize = fileData.length;
                int maxChunkSize = 30720;
                int chunkCount = (totalSize + maxChunkSize - 1) / maxChunkSize;
                int chunkSize = (totalSize + chunkCount - 1) / chunkCount;

                int offset = 0;
                while (offset < totalSize) {
                    if (!session.isValid()) {
                        return;
                    }
                    int length = Math.min(chunkSize, totalSize - offset);

                    int garbageLen = 16 + SECURE_RANDOM.nextInt(48);
                    byte[] garbage = new byte[garbageLen];
                    SECURE_RANDOM.nextBytes(garbage);

                    boolean success;
                    try (CoreBuffer out = CoreBuffer.create()) {
                        out.writeGarbageHeader(garbageLen, garbage);
                        out.writeVarInt(5);
                        out.writeVarLong(hashes[0]);
                        out.writeVarLong(hashes[1]);
                        out.writeVarInt(totalSize);
                        out.writeVarInt(offset);
                        out.writeVarInt(length);
                        out.raw().writeBytes(fileData, offset, length);

                        CoreCrypt.EncryptedPacket packet = CoreCrypt.encryptPacket(out.toArray(), session.key1, false);
                        limiter.acquire(packet.data().length);
                        success = syncSendData(session.playerId, ByteBuffer.wrap(packet.data()), session.traffic);
                    }
                    if (success) {
                        offset += length;
                    } else {
                        return;
                    }
                }
            }
            session.complete();
        } catch (Throwable t) {
            YesSteveModel.LOGGER.warn("Failed to send model chunks to {}", session.playerName, t);
            session.abort(true);
        }
    }

    private static class SyncTask {
        private final UUID[] playerIds;
        private final String[] playerNames;
        private final Object state;
        private final List<ServerSyncSession> sessions = new ArrayList<>();
        private final AtomicInteger pendingPlayers;
        private final Map<UUID, Object> playerErrors = new ConcurrentHashMap<>();
        private final AtomicBoolean completed = new AtomicBoolean();

        private SyncTask(UUID[] playerIds, String[] playerNames, Object state) {
            this.playerIds = playerIds;
            this.playerNames = playerNames;
            this.state = state;
            this.pendingPlayers = new AtomicInteger(playerIds.length);
        }

        void onSessionDone(ServerSyncSession session, @Nullable Component error) {
            if (error != null) {
                playerErrors.put(session.playerId, error);
            }
            if (pendingPlayers.decrementAndGet() <= 0 && completed.compareAndSet(false, true)) {
                boolean allFailed = !playerErrors.isEmpty() && playerErrors.size() >= playerIds.length;
                SyncModelResult result = allFailed
                        ? new SyncModelResult(false, Component.translatable("error.yes_steve_model.sync_failed"), playerIds, null)
                        : new SyncModelResult(true, null, playerIds, playerErrors);
                syncTaskComplete(result, state);
            }
        }
    }

    /**
     * 单个玩家的同步会话
     */
    private static class ServerSyncSession {
        private final SyncTask task;
        private final UUID playerId;
        private final String playerName;
        private final TrafficContext traffic = new TrafficContext();
        private volatile int step;
        private volatile boolean invalid;
        private volatile byte[] key1;
        private volatile byte[] clientNextKey;
        private volatile byte[] clientKey;
        private volatile List<ServerModel> allowedModels = List.of();

        private ServerSyncSession(SyncTask task, UUID playerId, String playerName) {
            this.task = task;
            this.playerId = playerId;
            this.playerName = playerName;
        }

        void start(String[] selectedModels) {
            try {
                if (!isValid()) {
                    return;
                }
                this.allowedModels = buildAllowedModels(playerId, selectedModels);
                this.clientKey = deriveClientKey(playerId);

                int garbageLen = 16 + SECURE_RANDOM.nextInt(48);
                byte[] garbage = new byte[garbageLen];
                SECURE_RANDOM.nextBytes(garbage);

                CoreCrypt.EncryptedPacket packet;
                try (CoreBuffer out = CoreBuffer.create()) {
                    out.writeGarbageHeader(garbageLen, garbage);
                    out.writeByte((byte) 0x01);
                    packet = CoreCrypt.encryptPacket(out.toArray(), CoreCrypt.BOOTSTRAP_KEY, true);
                }
                this.key1 = packet.nextKey();
                this.step = 1;

                if (!syncSendData(playerId, ByteBuffer.wrap(packet.data()), traffic)) {
                    throw new IOException("Failed to send handshake packet");
                }
                scheduleTimeout();
            } catch (Throwable t) {
                YesSteveModel.LOGGER.warn("Failed to start model sync for {}", playerName, t);
                abort(true);
            }
        }

        synchronized void onData(byte[] packet) {
            if (!isValid()) {
                return;
            }
            try {
                if (step == 1) {
                    // 等待客户端回执
                    byte[] decrypted = CoreCrypt.decryptPacket(packet, key1);
                    if (decrypted.length < 56) {
                        return;
                    }
                    this.clientNextKey = Arrays.copyOfRange(decrypted, decrypted.length - 56, decrypted.length);
                    byte[] payload = Arrays.copyOfRange(decrypted, 0, decrypted.length - 56);
                    try (CoreBuffer buf = new CoreBuffer(payload)) {
                        buf.skipGarbageHeader();
                        if (buf.readByte() != 0x02) {
                            return;
                        }
                    }
                    step = 2;
                    sendCatalogPacket(this);
                } else if (step == 2) {
                    // 等待客户端的模型请求
                    byte[] decrypted = CoreCrypt.decryptPacket(packet, key1);
                    try (CoreBuffer buf = new CoreBuffer(decrypted)) {
                        buf.skipGarbageHeader();
                        if (buf.readByte() != 0x04) {
                            return;
                        }
                        int count = buf.readVarInt();
                        List<long[]> requestedHashes = new ArrayList<>();
                        for (int i = 0; i < count; i++) {
                            requestedHashes.add(new long[]{buf.readVarLong(), buf.readVarLong()});
                        }
                        step = 3;
                        sendModelChunks(this, requestedHashes);
                    }
                }
            } catch (Throwable t) {
                YesSteveModel.LOGGER.warn("Model sync error for {}", playerName, t);
                abort(true);
            }
        }

        boolean isValid() {
            return !invalid && !Thread.currentThread().isInterrupted();
        }

        private void scheduleTimeout() {
            SYNC_WATCHDOG.schedule(() -> {
                if (isValid() && SYNC_SESSIONS.get(playerId) == this) {
                    YesSteveModel.LOGGER.warn("Model sync to {} timed out", playerName);
                    abort(true);
                }
            }, getSyncTimeoutSeconds(), TimeUnit.SECONDS);
        }

        void complete() {
            invalid = true;
            if (SYNC_SESSIONS.remove(playerId, this)) {
                task.onSessionDone(this, null);
            }
        }

        /**
         * 被新会话取代，静默结束
         */
        void invalidate() {
            invalid = true;
            task.onSessionDone(this, null);
        }

        void abort(boolean withError) {
            invalid = true;
            if (SYNC_SESSIONS.remove(playerId, this)) {
                task.onSessionDone(this, withError ? Component.translatable("error.yes_steve_model.player_sync_failed", playerName) : null);
            }
        }
    }

    private static class ServerPackData {
        public String folderPath;
        public byte[] iconData;
        public int iconWidth;
        public int iconHeight;
        public int iconFormat;
        public String name;
        public String description;
        public Map<String, Map<String, String>> lang;
    }
}
