package com.clouddrive.vfs.provider.impl;

import com.clouddrive.vfs.model.MountConfig;
import com.clouddrive.vfs.model.VfsNode;
import com.clouddrive.vfs.provider.StorageProvider;
import com.clouddrive.vfs.repository.MountConfigRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

@Component("routingStorageProvider")
@Primary
public class RoutingStorageProvider implements StorageProvider {

    private final MountConfigRepository repository;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConcurrentHashMap<String, StorageProvider> providers = new ConcurrentHashMap<>();

    public RoutingStorageProvider(MountConfigRepository repository) {
        this.repository = repository;
    }

    @PostConstruct
    public void init() {
        reloadMounts();
    }

    public synchronized void reloadMounts() {
        System.out.println("🔄 正在加载虚拟文件系统挂载点...");
        providers.clear();

        List<MountConfig> configs = repository.findAll();
        if (configs.isEmpty()) {
            // 首次启动，数据库为空时，自动注册默认的本地磁盘挂载点
            MountConfig defaultLocal = new MountConfig(
                    "本地测试磁盘",
                    "/local",
                    "local",
                    "{\"rootDir\":\"e:/study/code/WebDAV-CloudDrive/mounted_root\"}",
                    "ACTIVE"
            );
            repository.save(defaultLocal);
            configs = List.of(defaultLocal);
        }

        for (MountConfig config : configs) {
            try {
                StorageProvider provider = createProvider(config);
                if (provider != null) {
                    String mountPath = config.getMountPath();
                    if (!mountPath.startsWith("/")) {
                        mountPath = "/" + mountPath;
                    }
                    if (mountPath.endsWith("/") && mountPath.length() > 1) {
                        mountPath = mountPath.substring(0, mountPath.length() - 1);
                    }
                    providers.put(mountPath, provider);
                    System.out.println("🔌 已成功挂载: [" + mountPath + "] -> " + config.getName());
                    config.setStatus("ACTIVE");
                    repository.save(config);
                }
            } catch (Exception e) {
                System.err.println("❌ 挂载配置失败: " + config.getMountPath() + ", 错误: " + e.getMessage());
                config.setStatus("ERROR");
                repository.save(config);
            }
        }
    }

    private StorageProvider createProvider(MountConfig config) throws Exception {
        JsonNode jsonNode = objectMapper.readTree(config.getConfigJson());
        if ("local".equalsIgnoreCase(config.getProviderType())) {
            String rootDir = jsonNode.path("rootDir").asText();
            LocalDiskProvider localDisk = new LocalDiskProvider(rootDir);
            return new CachingStorageProvider(localDisk);
        } else if ("aliyun".equalsIgnoreCase(config.getProviderType())) {
            AliyunDriveProvider aliyun = new AliyunDriveProvider(
                    jsonNode.path("clientId").asText(),
                    jsonNode.path("clientSecret").asText(),
                    jsonNode.path("refreshToken").asText(),
                    jsonNode.path("driveId").asText()
            );
            return new CachingStorageProvider(aliyun);
        }
        return null;
    }

    @Override
    public String getProviderId() {
        return "routing-provider";
    }

    private static class ResolvedProvider {
        final StorageProvider provider;
        final String subPath;
        final String prefix;

        ResolvedProvider(StorageProvider provider, String subPath, String prefix) {
            this.provider = provider;
            this.subPath = subPath;
            this.prefix = prefix;
        }
    }

    private ResolvedProvider resolveProvider(String path) {
        if ("/".equals(path) || path.isEmpty()) {
            return null; // 根目录
        }

        String normalized = path.replace("\\", "/");
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }

        String bestPrefix = null;
        for (String prefix : providers.keySet()) {
            if (normalized.equals(prefix) || normalized.startsWith(prefix + "/")) {
                if (bestPrefix == null || prefix.length() > bestPrefix.length()) {
                    bestPrefix = prefix;
                }
            }
        }

        if (bestPrefix == null) {
            return null;
        }

        StorageProvider provider = providers.get(bestPrefix);
        String subPath = normalized.substring(bestPrefix.length());
        if (subPath.isEmpty()) {
            subPath = "/";
        }
        if (!subPath.startsWith("/")) {
            subPath = "/" + subPath;
        }

        return new ResolvedProvider(provider, subPath, bestPrefix);
    }

    private VfsNode rewriteNodePath(VfsNode node, String prefix) {
        if (node == null) return null;
        String newPath = prefix + node.path();
        if (newPath.startsWith("//")) {
            newPath = newPath.substring(1);
        }
        return new VfsNode(
                node.id(),
                node.name(),
                newPath,
                node.isDirectory(),
                node.size(),
                node.lastModified(),
                node.providerId()
        );
    }

    @Override
    public VfsNode getMetadata(String path) {
        if ("/".equals(path) || path.isEmpty()) {
            return new VfsNode("root-id", "/", "/", true, 0, LocalDateTime.now(), getProviderId());
        }

        ResolvedProvider resolved = resolveProvider(path);
        if (resolved == null) {
            return null;
        }

        VfsNode meta = resolved.provider.getMetadata(resolved.subPath);
        if (meta == null && "/".equals(resolved.subPath)) {
            String name = resolved.prefix.substring(1);
            MountConfig cfg = repository.findByMountPath(resolved.prefix);
            if (cfg != null) {
                name = cfg.getName();
            }
            return new VfsNode("mount-" + resolved.prefix.hashCode(), name, resolved.prefix, true, 0, LocalDateTime.now(), getProviderId());
        }

        return rewriteNodePath(meta, resolved.prefix);
    }

    @Override
    public List<VfsNode> listChildren(String path) {
        if ("/".equals(path) || path.isEmpty()) {
            List<VfsNode> children = new ArrayList<>();
            List<MountConfig> configs = repository.findAll();
            for (MountConfig config : configs) {
                if ("ACTIVE".equalsIgnoreCase(config.getStatus())) {
                    children.add(new VfsNode(
                            "mount-" + config.getId(),
                            config.getName(),
                            config.getMountPath(),
                            true,
                            0,
                            LocalDateTime.now(),
                            getProviderId()
                    ));
                }
            }
            return children;
        }

        ResolvedProvider resolved = resolveProvider(path);
        if (resolved == null) {
            return Collections.emptyList();
        }

        List<VfsNode> children = resolved.provider.listChildren(resolved.subPath);
        List<VfsNode> rewritten = new ArrayList<>();
        for (VfsNode child : children) {
            rewritten.add(rewriteNodePath(child, resolved.prefix));
        }
        return rewritten;
    }

    @Override
    public InputStream downloadFile(String path, long offset, long length) {
        ResolvedProvider resolved = resolveProvider(path);
        if (resolved == null) return null;
        return resolved.provider.downloadFile(resolved.subPath, offset, length);
    }

    @Override
    public OutputStream uploadFile(String path, long size) {
        ResolvedProvider resolved = resolveProvider(path);
        if (resolved == null) {
            throw new RuntimeException("找不到匹配的挂载驱动: " + path);
        }
        return resolved.provider.uploadFile(resolved.subPath, size);
    }

    @Override
    public boolean createFolder(String path) {
        ResolvedProvider resolved = resolveProvider(path);
        if (resolved == null) return false;
        return resolved.provider.createFolder(resolved.subPath);
    }

    @Override
    public boolean rename(String srcPath, String destPath) {
        ResolvedProvider srcResolved = resolveProvider(srcPath);
        ResolvedProvider destResolved = resolveProvider(destPath);
        if (srcResolved == null || destResolved == null) return false;

        if (!srcResolved.prefix.equals(destResolved.prefix)) {
            return false;
        }

        return srcResolved.provider.rename(srcResolved.subPath, destResolved.subPath);
    }

    @Override
    public boolean delete(String path) {
        ResolvedProvider resolved = resolveProvider(path);
        if (resolved == null) return false;
        return resolved.provider.delete(resolved.subPath);
    }
}
