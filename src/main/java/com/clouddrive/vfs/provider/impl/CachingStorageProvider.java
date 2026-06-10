package com.clouddrive.vfs.provider.impl;

import com.clouddrive.vfs.model.VfsNode;
import com.clouddrive.vfs.provider.StorageProvider;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

public class CachingStorageProvider implements StorageProvider {

    private final StorageProvider delegate;

    // 元数据本地缓存 (使用 Optional 防止缓存击穿)
    private final Cache<String, Optional<VfsNode>> metadataCache = Caffeine.newBuilder()
            .expireAfterWrite(5, TimeUnit.MINUTES)
            .maximumSize(10000)
            .build();

    // 目录子节点列表本地缓存
    private final Cache<String, List<VfsNode>> childrenCache = Caffeine.newBuilder()
            .expireAfterWrite(5, TimeUnit.MINUTES)
            .maximumSize(2000)
            .build();

    public CachingStorageProvider(StorageProvider delegate) {
        this.delegate = delegate;
        System.out.println("⚡ CachingStorageProvider (多级缓存驱动装饰器) 已成功启用，目标驱动: " + delegate.getProviderId());
    }

    @Override
    public String getProviderId() {
        return "cached-" + delegate.getProviderId();
    }

    @Override
    public VfsNode getMetadata(String path) {
        Optional<VfsNode> cached = metadataCache.get(path, p -> {
            VfsNode meta = delegate.getMetadata(p);
            return Optional.ofNullable(meta);
        });
        return cached.orElse(null);
    }

    @Override
    public List<VfsNode> listChildren(String path) {
        return childrenCache.get(path, p -> delegate.listChildren(p));
    }

    @Override
    public InputStream downloadFile(String path, long offset, long length) {
        // 下载文件流不需要缓存，直接透传底层
        return delegate.downloadFile(path, offset, length);
    }

    @Override
    public OutputStream uploadFile(String path, long size) {
        // 上传文件是写入操作，我们需要拦截它以失效缓存
        OutputStream out = delegate.uploadFile(path, size);
        // 上传文件完毕或过程中，直接清除缓存保证一致性
        invalidate(path);
        return new OutputStream() {
            @Override
            public void write(int b) throws java.io.IOException {
                out.write(b);
            }
            @Override
            public void write(byte[] b, int off, int len) throws java.io.IOException {
                out.write(b, off, len);
            }
            @Override
            public void flush() throws java.io.IOException {
                out.flush();
            }
            @Override
            public void close() throws java.io.IOException {
                out.close();
                // 确保流彻底关闭后，缓存再次失效，保证元数据同步
                invalidate(path);
            }
        };
    }

    @Override
    public boolean createFolder(String path) {
        boolean success = delegate.createFolder(path);
        if (success) {
            invalidate(path);
        }
        return success;
    }

    @Override
    public boolean rename(String srcPath, String destPath) {
        boolean success = delegate.rename(srcPath, destPath);
        if (success) {
            invalidate(srcPath);
            invalidate(destPath);
        }
        return success;
    }

    @Override
    public boolean delete(String path) {
        boolean success = delegate.delete(path);
        if (success) {
            invalidate(path);
        }
        return success;
    }

    /**
     * 强一致性缓存失效策略
     */
    private void invalidate(String path) {
        metadataCache.invalidate(path);
        childrenCache.invalidate(path);

        // 失效父节点的子节点列表缓存以及父节点本身的元数据
        String parentPath = getParentPath(path);
        if (parentPath != null) {
            childrenCache.invalidate(parentPath);
            metadataCache.invalidate(parentPath);
        }
    }

    private String getParentPath(String path) {
        if (path == null || "/".equals(path) || path.isEmpty()) {
            return null;
        }
        int lastSlash = path.lastIndexOf('/');
        if (lastSlash <= 0) {
            return "/";
        }
        return path.substring(0, lastSlash);
    }
}
