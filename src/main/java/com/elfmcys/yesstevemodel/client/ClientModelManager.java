package com.elfmcys.yesstevemodel.client;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.model.ClientModel;
import com.elfmcys.yesstevemodel.client.model.ClientModelAssembler;
import com.elfmcys.yesstevemodel.client.model.ClientModelBuilder;
import com.elfmcys.yesstevemodel.client.model.ClientModelSyncListener;
import com.elfmcys.yesstevemodel.client.model.ModelPackInfo;
import com.elfmcys.yesstevemodel.client.model.data.ClientModelData;
import com.elfmcys.yesstevemodel.client.texture.CustomTextureManager;
import com.elfmcys.yesstevemodel.client.texture.NativeTexture;
import com.elfmcys.yesstevemodel.client.texture.TextureHolder;
import com.elfmcys.yesstevemodel.core.ClientCache;
import com.elfmcys.yesstevemodel.core.CoreBuffer;
import com.elfmcys.yesstevemodel.core.CoreCrypt;
import com.elfmcys.yesstevemodel.core.format.BinaryModelReader;
import com.elfmcys.yesstevemodel.core.format.FolderModelReader;
import com.elfmcys.yesstevemodel.core.format.RawYsmModel;
import com.elfmcys.yesstevemodel.model.ServerModelManager;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.SyncDataToServer;
import com.elfmcys.yesstevemodel.util.ModelIdUtil;
import com.elfmcys.yesstevemodel.util.ThreadTools;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.objects.Object2ReferenceMaps;
import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkDirection;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.logging.log4j.message.StringFormattedMessage;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

// Native Access
public class ClientModelManager {
    // 以 Model Path 为索引
    private static volatile Map<String, ClientModel> MODELS = Object2ReferenceMaps.emptyMap();
    // 以 Pack Path 为索引
    private static volatile Map<String, ModelPackInfo> PACKS = new Object2ReferenceOpenHashMap<>();

    private static volatile ClientModel DEFAULT_MODEL;
    private static volatile Runnable DEFAULT_MODEL_INIT;
    private static TextureHolder DEFAULT_TEXTURE_HOLDER;

    private static final ConcurrentLinkedQueue<Pair<ClientModel, String>> NEW_MODEL_QUEUE = new ConcurrentLinkedQueue<>();

    private static final WeakHashMap<ClientModelSyncListener, Object> LISTENERS = new WeakHashMap<>();

    private static final SyncState SYNC_STATE = new SyncState();
    private static volatile Connection LAST_CONNECTION;

    public static SyncState getSyncState() {
        RenderSystem.assertOnGameThread();
        return SYNC_STATE;
    }

    public static Map<String, ClientModel> getModels() {
        return MODELS;
    }

    public static Map<String, ModelPackInfo> getPacks() {
        return PACKS;
    }

    public static Optional<ClientModel> getModel(String modelId) {
        return Optional.ofNullable(MODELS.get(modelId));
    }

    public static ClientModel getDefaultModel() {
        setupDefaultModel();
        return DEFAULT_MODEL;
    }

    public static ResourceLocation getDefaultModelTextureId() {
        return DEFAULT_TEXTURE_HOLDER.id().get();
    }

    // listener 以弱引用的方式存储，需要自己 hold 一个强引用防止被回收
    @SuppressWarnings("UnusedReturnValue")
    public static <T extends ClientModelSyncListener> T addSyncListener(T listener) {
        LISTENERS.put(listener, null);
        return listener;
    }

    // 可以不显式调用，会由 GC 自动回收
    public static void removeSyncListener(ClientModelSyncListener listener) {
        LISTENERS.remove(listener, null);
    }

    private static void invokeListener(Consumer<ClientModelSyncListener> consumer) {
        for (var listener : LISTENERS.keySet()) {
            try {
                consumer.accept(listener);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
    }

    public static void syncAbort() {
        syncReceiveData(null);
        Minecraft.getInstance().execute(() -> {
            SYNC_STATE.setType(SyncStateType.WAITING);
        });
    }

    // Native Access: 在 worker 线程上调用
    @SuppressWarnings("unused")
    private static void syncSendData(ByteBuffer data) {
        if (Minecraft.getInstance().player != null) {
            try {
                NetworkHandler.CHANNEL.sendToServer(new SyncDataToServer(data));
            } catch (Exception e) {
                e.printStackTrace();
            }
        } else {
            var connection = LAST_CONNECTION;
            if (!connection.isConnected()) {
                return;
            }
            try {
                Packet<?> packet = NetworkHandler.CHANNEL.toVanillaPacket(new SyncDataToServer(data), NetworkDirection.PLAY_TO_SERVER);
                connection.send(packet);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    // 只能接收 DirectByteBuffer
    public static void syncReceiveData(Connection connection, ByteBuffer data) {
        LAST_CONNECTION = connection;
        syncReceiveData(data);
    }

    // 只能接收 DirectByteBuffer
    private static void syncReceiveData(ByteBuffer data) {
        if (data != null && !data.hasRemaining() && data.position() > 0) {
            data.flip();
        }
        if (data == null || !data.hasRemaining()) {
            resetSyncState();
            return;
        }
        byte[] packet = new byte[data.remaining()];
        data.get(packet);
        // 协议处理全部移交 worker 线程，保持报文顺序
        MODEL_SYNC_EXECUTOR.submit(() -> processPacket(packet));
    }

    private static void processPacket(byte[] packet) {
        try {
            if (syncStep == 1) {
                handleHandshakePacket(CoreCrypt.decryptPacket(packet, CoreCrypt.BOOTSTRAP_KEY));
            } else if (syncStep == 2) {
                handleCatalogPacket(CoreCrypt.decryptPacket(packet, lastKey));
            } else if (syncStep == 3) {
                handleChunkPacket(CoreCrypt.decryptPacket(packet, key1));
            }
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error("Model sync error at step {}", syncStep, t);
            syncFailed(Component.translatable("error.yes_steve_model.sync_failed"));
        }
    }

    public static void receiveServerInfo() {
        if (Minecraft.getInstance().isLocalServer()) {
            SYNC_STATE.setType(SyncStateType.LOADING);
        } else {
            SYNC_STATE.setType(SyncStateType.IDLE);
        }
        invokeListener(ClientModelSyncListener::onReceiveServerInfo);
    }

    // Native Access
    @SuppressWarnings("unused")
    private static void syncPreparation(int total) {
        if (total == -1) {
            Minecraft.getInstance().execute(() -> {
                SYNC_STATE.setType(SyncStateType.PREPARING);
                invokeListener(ClientModelSyncListener::onSyncPreparation);
            });
        } else {
            Minecraft.getInstance().execute(() -> {
                if (total > 0) {
                    SYNC_STATE.setSyncing(total);
                } else {
                    SYNC_STATE.setType(SyncStateType.IDLE);
                }
                invokeListener(listener -> listener.onSyncProgression(total, 0));
            });
        }
    }

    /**
     * 每次同步开始时调用，
     * 注意不在主线程上。
     */
    // Native Access
    @SuppressWarnings("unused")
    private static void updateModelPackInfo(ModelPackInfo[] list) {
        var packs = new Object2ReferenceOpenHashMap<String, ModelPackInfo>();
        for (var pack : list) {
            if (StringUtils.isBlank(pack.name())) {
                pack = new ModelPackInfo(
                        pack.hierarchy(),
                        ModelIdUtil.getLastFolderName(pack.hierarchy()),
                        pack.desc(),
                        pack.icon(),
                        pack.lang()
                );
            }
            packs.put(pack.hierarchy(), pack);
            final NativeTexture icon = pack.icon();
            if (icon != null) {
                final ResourceLocation id = ModelIdUtil.getModelPackIconId(pack.hierarchy());
                Minecraft.getInstance().submit(() -> {
                    Minecraft.getInstance().textureManager.register(id, icon);
                });
            }
        }

        for (var oldPack : PACKS.values()) {
            if (!packs.containsKey(oldPack.hierarchy()) && oldPack.icon() != null) {
                final ResourceLocation id = ModelIdUtil.getModelPackIconId(oldPack.hierarchy());
                Minecraft.getInstance().submit(() -> Minecraft.getInstance().textureManager.release(id));
            }
        }

        PACKS = packs;
    }

    // Native Access
    // 在 model pack 同步之后调用，注意不在主线程上
    @SuppressWarnings("all")
    private static void alterModel(
            String @Nullable [] removedModelIds,
            String @Nullable [] alterModelIds,
            String @Nullable [] dstModelIds,
            boolean @Nullable [] needAuth) {
        Minecraft.getInstance().execute(() -> {
            var models = new Object2ReferenceOpenHashMap<>(MODELS);

            if (removedModelIds != null) {
                var removedList = new ArrayList<ClientModel>(removedModelIds.length);
                for (String removedModelId : removedModelIds) {
                    var removedModel = models.remove(removedModelId);
                    if (removedModel != null) {
                        removedList.add(removedModel);
                    }
                }
                Minecraft.getInstance().execute(() -> {
                    for (var removedModel : removedList) {
                        for (var texture : removedModel.registeredTextureIds()) {
                            CustomTextureManager.release(texture);
                        }
                    }
                });
            }

            if (alterModelIds != null) {
                ClientModel[] alterModels = new ClientModel[alterModelIds.length];
                for (var i = 0; i < alterModelIds.length; i++) {
                    alterModels[i] = models.remove(alterModelIds[i]);
                }
                for (var i = 0; i < alterModels.length; i++) {
                    var model = alterModels[i];
                    if (model != null) {
                        model.clientInfo().setNeedAuth(needAuth[i]);
                        models.put(dstModelIds[i], model);
                    }
                }
            }

            MODELS = models;

            if ((removedModelIds != null && removedModelIds.length > 0)
                || (alterModelIds != null && alterModelIds.length > 0)) {
                invokeListener(listener -> listener.onAlterModels(models));
            }
        });
    }

    // Native Access
    @SuppressWarnings("unused")
    private static void addModel(@Nullable ClientModelData modelData, String modelPath, boolean isDefault, boolean isNeedAuth) {
        if (isDefault) {
            DEFAULT_MODEL_INIT = () -> {
                addModelInternal(modelData, modelPath, true, false);
            };
            return;
        }
        setupDefaultModel();
        addModelInternal(modelData, modelPath, false, isNeedAuth);
    }

    public static void setupDefaultModel() {
        // 暂时先这样
        var init = DEFAULT_MODEL_INIT;
        if (init != null) {
            synchronized (init) {
                init = DEFAULT_MODEL_INIT;
                if (init != null) {
                    init.run();
                    DEFAULT_MODEL_INIT = null;
                }
            }
        }
    }

    private static void addModelInternal(@Nullable ClientModelData modelData, String modelPath, boolean isDefault, boolean isNeedAuth) {
        if (modelData != null) {
            ClientModel model;
            try {
                model = ClientModelBuilder.build(modelData, isDefault, isNeedAuth);
            } catch (Exception e) {
                if (isDefault) {
                    throw e;
                }
                YesSteveModel.LOGGER.error(new StringFormattedMessage("Failed to process {}", modelPath), e);
                return;
            }
            NEW_MODEL_QUEUE.add(Pair.of(model, modelPath));
            if (isDefault) {
                DEFAULT_MODEL = model;
                Minecraft.getInstance().execute(() -> {
                    DEFAULT_TEXTURE_HOLDER = CustomTextureManager.register(model.playerModel().textures().getValueAt(0), true);
                });
                return;
            }
        }

        Minecraft.getInstance().execute(() -> {
            if (SYNC_STATE.type == SyncStateType.SYNCING) {
                var received = ++SYNC_STATE.received;
                if (received == SYNC_STATE.total) {
                    SYNC_STATE.setType(SyncStateType.IDLE);
                }
                invokeListener(listener -> listener.onSyncProgression(SYNC_STATE.getTotal(), received));
            }
        });
    }

    // Native Access
    @SuppressWarnings("unused")
    private static void syncAborted() {
        Minecraft.getInstance().execute(() -> {
            SYNC_STATE.setType(SyncStateType.IDLE);
            invokeListener(ClientModelSyncListener::onSyncAbort);
        });
    }

    // Native Access
    @SuppressWarnings("unused")
    private static void syncFailed(@Nullable Object msg) {
        Minecraft.getInstance().execute(() -> {
            SYNC_STATE.setType(SyncStateType.IDLE);
            invokeListener(listener -> listener.onSyncFailed(msg == null ? null : (Component) msg));
            if (msg instanceof Component component) {
                var player = Minecraft.getInstance().player;
                if (player != null) {
                    Minecraft.getInstance().player.sendSystemMessage(component);
                }
                YesSteveModel.LOGGER.error(component.getString(256));
            }
        });
    }

    public static void tick() {
        if (NEW_MODEL_QUEUE.isEmpty()) {
            return;
        }
        var models = new Object2ReferenceOpenHashMap<>(MODELS);
        while (true) {
            var pair = NEW_MODEL_QUEUE.poll();
            if (pair == null) {
                break;
            }
            models.put(pair.getRight(), pair.getLeft());
        }
        MODELS = models;
        invokeListener(listener ->
                listener.onNewModelLoaded(models));
    }

    public static int getNewModelQueueSize() {
        return NEW_MODEL_QUEUE.size();
    }

    public static class SyncState {
        private SyncStateType type = SyncStateType.WAITING;
        private int total = -1;
        private int received = -1;

        public SyncStateType getType() {
            return type;
        }

        public int getReceived() {
            return received;
        }

        public int getTotal() {
            return total;
        }

        public void setType(SyncStateType type) {
            this.type = type;
            this.total = -1;
            this.received = -1;
        }

        public void setSyncing(int total) {
            this.type = SyncStateType.SYNCING;
            this.total = total;
            this.received = 0;
        }
    }

    public enum SyncStateType {
        WAITING,
        LOADING,
        IDLE,
        PREPARING,
        SYNCING,
    }

    // ==================== core 客户端实现 ====================

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    // 同步协议状态
    private static volatile int syncStep = 1;
    // 服务器会话密钥（0x02/0x04 加密、0x05 解密）
    private static volatile byte[] key1;
    // 客户端轮换密钥（0x03 解密）
    private static volatile byte[] lastKey;
    // 服务器缓存密钥（下发数据的转置源）
    private static volatile byte[] serverKey;
    // 客户端缓存密钥（本地缓存的加解密密钥）
    private static volatile byte[] clientKey;
    private static volatile String currentCacheFolderName;

    private static final AtomicInteger MODEL_LOAD_GENERATION = new AtomicInteger();
    private static final Map<UUID, ServerModelContext> SERVER_MODELS = new ConcurrentHashMap<>();
    private static final List<ServerModelContext> REQUESTED_MODELS = new ArrayList<>();
    private static volatile long lastChunkTime;

    // 模型下载与解析的串行执行器
    private static final ExecutorService MODEL_SYNC_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "YSM Model Sync");
        thread.setDaemon(true);
        return thread;
    });
    private static final ScheduledExecutorService SYNC_WATCHDOG = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "YSM Sync Watchdog");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * 加载内置的默认模型，客户端 core 初始化时调用
     */
    public static void loadDefaultModel() {
        ThreadTools.submit(() -> {
            try {
                String embeddedPath = System.getenv("EMBEDDED_MODEL_PATH");
                Path defaultPath;
                if (embeddedPath != null && !embeddedPath.isBlank()) {
                    defaultPath = Path.of(embeddedPath).resolve(ModelIdUtil.DEFAULT_MODEL_ID);
                } else {
                    URL resourceUrl = YesSteveModel.class.getResource("/assets/yes_steve_model/builtin/default");
                    if (resourceUrl == null) {
                        YesSteveModel.LOGGER.error("Builtin default model not found in mod file");
                        return;
                    }
                    URI uri = resourceUrl.toURI();
                    if ("jar".equals(uri.getScheme())) {
                        FileSystem jarFs;
                        try {
                            jarFs = FileSystems.getFileSystem(uri);
                        } catch (FileSystemNotFoundException e) {
                            jarFs = FileSystems.newFileSystem(uri, Map.of());
                        }
                        defaultPath = jarFs.getPath("/assets/yes_steve_model/builtin/default");
                    } else {
                        defaultPath = Path.of(uri);
                    }
                }

                RawYsmModel raw;
                try (FolderModelReader reader = new FolderModelReader(defaultPath)) {
                    raw = reader.deserialize();
                }
                addModel(ClientModelAssembler.build(raw), ModelIdUtil.DEFAULT_MODEL_ID, true, false);
            } catch (Throwable t) {
                YesSteveModel.LOGGER.error("Failed to load builtin default model", t);
            }
        });
    }

    /**
     * 关闭 core 的线程池
     */
    public static void shutdownCore() {
        MODEL_SYNC_EXECUTOR.shutdown();
        SYNC_WATCHDOG.shutdown();
    }

    private static void resetSyncState() {
        MODEL_LOAD_GENERATION.incrementAndGet();
        syncStep = 1;
        key1 = null;
        lastKey = null;
        serverKey = null;
        clientKey = null;
        currentCacheFolderName = null;
        synchronized (REQUESTED_MODELS) {
            REQUESTED_MODELS.clear();
        }
        for (ServerModelContext ctx : SERVER_MODELS.values()) {
            deleteQuietly(ctx.downloadFile);
        }
        SERVER_MODELS.clear();
        syncAborted();
    }

    private static void handleHandshakePacket(byte[] decrypted) {
        // 报文末尾的 56 字节是服务器轮换密钥
        key1 = Arrays.copyOfRange(decrypted, decrypted.length - 56, decrypted.length);
        syncStep = 2;
        syncPreparation(-1);

        int garbageLen = 16 + SECURE_RANDOM.nextInt(48);
        byte[] garbage = new byte[garbageLen];
        SECURE_RANDOM.nextBytes(garbage);
        try (CoreBuffer out = CoreBuffer.create()) {
            out.writeGarbageHeader(garbageLen, garbage);
            out.writeByte((byte) 0x02);
            out.writeByte((byte) 0x00);
            CoreCrypt.EncryptedPacket result = CoreCrypt.encryptPacket(out.toArray(), key1, true);
            lastKey = result.nextKey();
            syncSendData(ByteBuffer.wrap(result.data()));
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error("Failed to reply handshake packet", t);
            syncFailed(Component.translatable("error.yes_steve_model.sync_failed"));
        }
    }

    private static void handleCatalogPacket(byte[] decrypted) {
        int generation = MODEL_LOAD_GENERATION.get();
        List<long[]> modelsToRequest = new ArrayList<>();
        try (CoreBuffer buf = new CoreBuffer(decrypted)) {
            buf.skipGarbageHeader();
            if (buf.readVarInt() != 3) {
                return;
            }

            long folderHash = buf.readVarLong();
            currentCacheFolderName = Long.toHexString(folderHash);
            byte[] serverKeyData = new byte[56];
            buf.raw().readBytes(serverKeyData);
            byte[] clientKeyData = new byte[56];
            buf.raw().readBytes(clientKeyData);
            serverKey = serverKeyData;
            clientKey = clientKeyData;

            Path cacheDir = ServerModelManager.getClientCacheDir().resolve(currentCacheFolderName);
            Map<UUID, Path> localCache = ClientCache.buildCacheIndex(cacheDir, clientKey);

            int modelCount = buf.readVarInt();
            syncPreparation(modelCount);

            Set<String> validServerModelIds = new HashSet<>();
            List<String> previousModelIds = new ArrayList<>();
            List<String> updatedModelIds = new ArrayList<>();
            List<Boolean> needAuthList = new ArrayList<>();

            for (int i = 0; i < modelCount; i++) {
                long hash1 = buf.readVarLong();
                long hash2 = buf.readVarLong();
                String modelId = buf.readString();
                boolean needAuth = buf.readVarInt() == 1;
                // 自定义皮肤模型标记，客户端无需使用
                buf.readVarInt();
                buf.readVarInt();

                ServerModelContext ctx = new ServerModelContext(hash1, hash2, modelId, needAuth, generation);
                SERVER_MODELS.put(ctx.uuid(), ctx);
                validServerModelIds.add(modelId);

                if (getModels().containsKey(modelId)) {
                    // 已在内存中的模型不再重新下载与解析
                    previousModelIds.add(modelId);
                    updatedModelIds.add(modelId);
                    needAuthList.add(needAuth);
                    addModel(null, modelId, false, needAuth);
                    continue;
                }

                Path cachedFile = localCache.get(ctx.uuid());
                if (cachedFile != null && ClientCache.verifyFileContent(cachedFile, hash1, hash2)) {
                    byte[] cacheKey = clientKey.clone();
                    MODEL_SYNC_EXECUTOR.submit(() -> parseCachedModel(cachedFile, cacheKey, ctx, generation));
                } else {
                    modelsToRequest.add(new long[]{hash1, hash2});
                    synchronized (REQUESTED_MODELS) {
                        REQUESTED_MODELS.add(ctx);
                    }
                }
            }

            // 模型包信息
            int packCount = buf.readVarInt();
            List<ModelPackInfo> packs = new ArrayList<>();
            for (int i = 0; i < packCount; i++) {
                String folderPath = buf.readString();
                NativeTexture icon = null;
                if (buf.readVarInt() != 0) {
                    byte[] iconData = buf.readByteArray();
                    int width = buf.readVarInt();
                    int height = buf.readVarInt();
                    // 图标均为编码后的图片字节，格式字段无需使用
                    buf.readVarInt();
                    buf.readVarInt();
                    icon = new NativeTexture(iconData, width, height);
                }
                String name = "";
                String desc = "";
                if (buf.readVarInt() != 0) {
                    name = buf.readString();
                    desc = buf.readString();
                }
                Map<String, Map<String, String>> lang = null;
                int langSize = buf.readVarInt();
                if (langSize > 0) {
                    lang = new HashMap<>();
                    for (int j = 0; j < langSize; j++) {
                        String locale = buf.readString();
                        int kvCount = buf.readVarInt();
                        Map<String, String> translations = new HashMap<>();
                        for (int k = 0; k < kvCount; k++) {
                            translations.put(buf.readString(), buf.readString());
                        }
                        lang.put(locale, translations);
                    }
                }
                packs.add(new ModelPackInfo(folderPath, name, desc, icon, lang));
            }
            updateModelPackInfo(packs.toArray(new ModelPackInfo[0]));

            // 已不在服务端的模型移除，保留的模型更新授权标记
            List<String> modelsToRemove = new ArrayList<>();
            for (String loadedId : getModels().keySet()) {
                if (!validServerModelIds.contains(loadedId)) {
                    modelsToRemove.add(loadedId);
                }
            }
            if (!modelsToRemove.isEmpty() || !previousModelIds.isEmpty()) {
                boolean[] needAuthArray = new boolean[needAuthList.size()];
                for (int j = 0; j < needAuthList.size(); j++) {
                    needAuthArray[j] = needAuthList.get(j);
                }
                alterModel(modelsToRemove.isEmpty() ? null : modelsToRemove.toArray(new String[0]),
                        previousModelIds.isEmpty() ? null : previousModelIds.toArray(new String[0]),
                        updatedModelIds.isEmpty() ? null : updatedModelIds.toArray(new String[0]),
                        needAuthArray);
            }

            syncStep = 3;
        }

        if (modelsToRequest.isEmpty()) {
            return;
        }

        // 请求缺失的模型
        try {
            int garbageLen = 16 + SECURE_RANDOM.nextInt(48);
            byte[] garbage = new byte[garbageLen];
            SECURE_RANDOM.nextBytes(garbage);
            try (CoreBuffer out = CoreBuffer.create()) {
                out.writeGarbageHeader(garbageLen, garbage);
                out.writeByte((byte) 0x04);
                out.writeVarInt(modelsToRequest.size());
                for (long[] hashes : modelsToRequest) {
                    out.writeVarLong(hashes[0]);
                    out.writeVarLong(hashes[1]);
                }
                CoreCrypt.EncryptedPacket result = CoreCrypt.encryptPacket(out.toArray(), key1, false);
                syncSendData(ByteBuffer.wrap(result.data()));
            }
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error("Failed to send model request packet", t);
            syncFailed(Component.translatable("error.yes_steve_model.sync_failed"));
            return;
        }

        lastChunkTime = System.currentTimeMillis();
        SYNC_WATCHDOG.schedule(() -> checkDownloadTimeout(generation), 60, TimeUnit.SECONDS);
    }

    /**
     * 下载长时间没有进展时，视为同步失败
     */
    private static void checkDownloadTimeout(int generation) {
        if (generation != MODEL_LOAD_GENERATION.get()) {
            return;
        }
        List<ServerModelContext> incomplete = new ArrayList<>();
        synchronized (REQUESTED_MODELS) {
            for (ServerModelContext ctx : REQUESTED_MODELS) {
                if (!ctx.downloadComplete) {
                    incomplete.add(ctx);
                }
            }
        }
        if (incomplete.isEmpty()) {
            return;
        }
        if (System.currentTimeMillis() - lastChunkTime < 60 * 1000L) {
            SYNC_WATCHDOG.schedule(() -> checkDownloadTimeout(generation), 60, TimeUnit.SECONDS);
            return;
        }
        YesSteveModel.LOGGER.error("Model sync timed out, {} model(s) not received", incomplete.size());
        for (ServerModelContext ctx : incomplete) {
            ctx.downloadComplete = true;
            deleteQuietly(ctx.downloadFile);
            addModel(null, ctx.modelId, false, ctx.needAuth);
        }
        syncFailed(Component.translatable("error.yes_steve_model.sync_failed"));
    }

    private static void handleChunkPacket(byte[] decrypted) {
        ServerModelContext ctx;
        byte[] chunk;
        int totalSize;
        int chunkOffset;
        try (CoreBuffer buf = new CoreBuffer(decrypted)) {
            buf.skipGarbageHeader();
            if (buf.readVarInt() != 5) {
                return;
            }
            long hash1 = buf.readVarLong();
            long hash2 = buf.readVarLong();
            ctx = SERVER_MODELS.get(new UUID(hash1, hash2));
            if (ctx == null || ctx.generation != MODEL_LOAD_GENERATION.get()) {
                YesSteveModel.LOGGER.warn("Received unexpected model chunk for {}:{}", Long.toHexString(hash1), Long.toHexString(hash2));
                return;
            }

            totalSize = buf.readVarInt();
            chunkOffset = buf.readVarInt();
            int chunkLength = buf.readVarInt();
            if (totalSize <= 0 || chunkOffset < 0 || chunkLength < 0 || chunkOffset > totalSize - chunkLength || chunkLength > buf.raw().readableBytes()) {
                throw new IllegalArgumentException("Invalid model chunk bounds");
            }
            chunk = new byte[chunkLength];
            buf.raw().readBytes(chunk);
        }
        lastChunkTime = System.currentTimeMillis();
        // 已在 worker 线程上，直接写入
        writeModelChunk(ctx, chunk, totalSize, chunkOffset);
    }

    private static void writeModelChunk(ServerModelContext ctx, byte[] chunk, int totalSize, int chunkOffset) {
        Path completedFile;
        synchronized (ctx) {
            if (ctx.downloadComplete || ctx.generation != MODEL_LOAD_GENERATION.get()) {
                return;
            }
            try {
                if (ctx.downloadFile == null) {
                    Path cacheDir = ServerModelManager.getClientCacheDir().resolve(currentCacheFolderName != null ? currentCacheFolderName : "default");
                    Files.createDirectories(cacheDir);
                    ctx.downloadFile = Files.createTempFile(cacheDir, ".ysm-download-", ".part");
                    ctx.totalSize = totalSize;
                    ctx.bytesReceived = 0;
                } else if (ctx.totalSize != totalSize) {
                    throw new IllegalArgumentException("Model size changed during transfer");
                }
                try (SeekableByteChannel channel = Files.newByteChannel(ctx.downloadFile, StandardOpenOption.WRITE)) {
                    channel.position(chunkOffset);
                    ByteBuffer buffer = ByteBuffer.wrap(chunk);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                }
                ctx.bytesReceived += chunk.length;
                if (ctx.bytesReceived < ctx.totalSize) {
                    return;
                }
                completedFile = ctx.downloadFile;
                ctx.downloadFile = null;
                ctx.downloadComplete = true;
            } catch (Throwable t) {
                YesSteveModel.LOGGER.error("Failed to write model chunk: {}", ctx.modelId, t);
                deleteQuietly(ctx.downloadFile);
                ctx.downloadFile = null;
                ctx.downloadComplete = true;
                addModel(null, ctx.modelId, false, ctx.needAuth);
                return;
            }
        }

        try {
            byte[] fileBuffer = Files.readAllBytes(completedFile);
            // 下发的数据以服务器密钥加密，转置为客户端密钥后再落盘缓存
            byte[] cacheData = CoreCrypt.transcodeServerToClientCache(fileBuffer, serverKey, clientKey, ctx.hash1, ctx.hash2);
            if (ctx.generation != MODEL_LOAD_GENERATION.get()) {
                return;
            }
            Path cacheDir = ServerModelManager.getClientCacheDir().resolve(currentCacheFolderName);
            Files.createDirectories(cacheDir);
            String cacheName = ClientCache.generateCacheFileName(ctx.hash1, ctx.hash2, clientKey);
            if (cacheName != null) {
                Files.write(cacheDir.resolve(cacheName), cacheData);
            }
            CoreCrypt.CachePayload payload = CoreCrypt.readCacheInPlace(cacheData, clientKey);
            parseAndAddModel(payload, ctx);
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error("Failed to parse downloaded model: {}", ctx.modelId, t);
            addModel(null, ctx.modelId, false, ctx.needAuth);
        } finally {
            deleteQuietly(completedFile);
        }
    }

    private static void parseCachedModel(Path cachedFile, byte[] cacheKey, ServerModelContext ctx, int generation) {
        try {
            if (generation != MODEL_LOAD_GENERATION.get()) {
                return;
            }
            byte[] fileBytes = Files.readAllBytes(cachedFile);
            if (generation != MODEL_LOAD_GENERATION.get()) {
                return;
            }
            CoreCrypt.CachePayload payload = CoreCrypt.readCacheInPlace(fileBytes, cacheKey);
            parseAndAddModel(payload, ctx);
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error("Failed to parse cached model: {}", ctx.modelId, t);
            addModel(null, ctx.modelId, false, ctx.needAuth);
        }
    }

    private static void parseAndAddModel(CoreCrypt.CachePayload payload, ServerModelContext ctx) {
        if (ctx.generation != MODEL_LOAD_GENERATION.get()) {
            return;
        }
        try (BinaryModelReader reader = new BinaryModelReader(payload.data(), payload.formatVersion())) {
            RawYsmModel raw = reader.deserializeKeepOpen();
            reader.parseFooter(raw);
            if (ctx.generation != MODEL_LOAD_GENERATION.get()) {
                return;
            }
            ClientModelData modelData = ClientModelAssembler.build(raw);
            if (ctx.generation != MODEL_LOAD_GENERATION.get()) {
                return;
            }
            addModel(modelData, ctx.modelId, false, ctx.needAuth);
        } catch (Throwable t) {
            YesSteveModel.LOGGER.error(new StringFormattedMessage("Failed to process {}", ctx.modelId), t);
            addModel(null, ctx.modelId, false, ctx.needAuth);
        }
    }

    private static void deleteQuietly(@Nullable Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (Throwable t) {
            YesSteveModel.LOGGER.warn("Failed to remove temporary model download: {}", path, t);
        }
    }

    /**
     * 服务端下发模型的接收上下文
     */
    private static class ServerModelContext {
        private final long hash1;
        private final long hash2;
        private final String modelId;
        private final boolean needAuth;
        private final int generation;

        private Path downloadFile;
        private int totalSize;
        private int bytesReceived;
        private volatile boolean downloadComplete;

        private ServerModelContext(long hash1, long hash2, String modelId, boolean needAuth, int generation) {
            this.hash1 = hash1;
            this.hash2 = hash2;
            this.modelId = modelId;
            this.needAuth = needAuth;
            this.generation = generation;
        }

        private UUID uuid() {
            return new UUID(hash1, hash2);
        }
    }
}
