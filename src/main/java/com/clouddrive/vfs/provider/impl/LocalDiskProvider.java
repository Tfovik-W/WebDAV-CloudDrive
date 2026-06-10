package com.clouddrive.vfs.provider.impl;

import com.clouddrive.vfs.model.VfsNode;
import com.clouddrive.vfs.provider.StorageProvider;
import org.springframework.stereotype.Component;

import java.io.*;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Component("localDiskProvider")
public class LocalDiskProvider implements StorageProvider {

    private final String rootDir;

    public LocalDiskProvider() {
        this("e:/study/code/WebDAV-CloudDrive/mounted_root");
    }

    public LocalDiskProvider(String rootDir) {
        this.rootDir = rootDir;
        File dir = new File(rootDir);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        System.out.println("📂 LocalDiskProvider 初始化，根目录为: " + dir.getAbsolutePath());
    }

    @Override
    public String getProviderId() {
        return "local-disk";
    }

    private File resolve(String virtualPath) {
        String safePath = virtualPath.replace("\\", "/");
        if (safePath.startsWith("/")) {
            safePath = safePath.substring(1);
        }
        return new File(rootDir, safePath);
    }

    private String getVirtualPath(File file) {
        String localPath = file.getAbsolutePath().replace("\\", "/");
        String rootAbsolutePath = new File(rootDir).getAbsolutePath().replace("\\", "/");
        
        if (localPath.equals(rootAbsolutePath)) {
            return "/";
        }
        
        if (localPath.startsWith(rootAbsolutePath)) {
            String subPath = localPath.substring(rootAbsolutePath.length());
            if (!subPath.startsWith("/")) {
                subPath = "/" + subPath;
            }
            return subPath;
        }
        return "/";
    }

    private VfsNode toVfsNode(File file) {
        String virtualPath = getVirtualPath(file);
        LocalDateTime lastModified = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(file.lastModified()), ZoneId.systemDefault());
        return new VfsNode(
                file.getAbsolutePath(),
                file.getName().isEmpty() ? "/" : file.getName(),
                virtualPath,
                file.isDirectory(),
                file.isDirectory() ? 0 : file.length(),
                lastModified,
                getProviderId()
        );
    }

    @Override
    public VfsNode getMetadata(String path) {
        File file = resolve(path);
        if (!file.exists()) {
            return null;
        }
        return toVfsNode(file);
    }

    @Override
    public List<VfsNode> listChildren(String path) {
        File file = resolve(path);
        if (!file.exists() || !file.isDirectory()) {
            return Collections.emptyList();
        }
        File[] files = file.listFiles();
        if (files == null) {
            return Collections.emptyList();
        }
        List<VfsNode> children = new ArrayList<>();
        for (File child : files) {
            children.add(toVfsNode(child));
        }
        return children;
    }

    @Override
    public InputStream downloadFile(String path, long offset, long length) {
        File file = resolve(path);
        if (!file.exists() || file.isDirectory()) {
            return null;
        }
        try {
            RandomAccessFile raf = new RandomAccessFile(file, "r");
            if (offset > 0) {
                raf.seek(offset);
            }
            return new BoundedInputStream(raf, length);
        } catch (IOException e) {
            throw new RuntimeException("读取本地文件失败: " + path, e);
        }
    }

    @Override
    public OutputStream uploadFile(String path, long size) {
        File file = resolve(path);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try {
            return new FileOutputStream(file);
        } catch (FileNotFoundException e) {
            throw new RuntimeException("创建本地文件输出流失败: " + path, e);
        }
    }

    @Override
    public boolean createFolder(String path) {
        File file = resolve(path);
        return file.mkdirs();
    }

    @Override
    public boolean rename(String srcPath, String destPath) {
        File srcFile = resolve(srcPath);
        File destFile = resolve(destPath);
        if (!srcFile.exists()) {
            return false;
        }
        File parent = destFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        return srcFile.renameTo(destFile);
    }

    @Override
    public boolean delete(String path) {
        File file = resolve(path);
        if (!file.exists()) {
            return false;
        }
        return deleteRecursively(file);
    }

    private boolean deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        return file.delete();
    }

    private static class BoundedInputStream extends InputStream {
        private final RandomAccessFile raf;
        private final long limit;
        private long readBytes = 0;

        public BoundedInputStream(RandomAccessFile raf, long limit) {
            this.raf = raf;
            this.limit = limit >= 0 ? limit : Long.MAX_VALUE;
        }

        @Override
        public int read() throws IOException {
            if (readBytes >= limit) {
                return -1;
            }
            int b = raf.read();
            if (b != -1) {
                readBytes++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (readBytes >= limit) {
                return -1;
            }
            long maxToRead = Math.min(len, limit - readBytes);
            int bytesRead = raf.read(b, off, (int) maxToRead);
            if (bytesRead != -1) {
                readBytes += bytesRead;
            }
            return bytesRead;
        }

        @Override
        public void close() throws IOException {
            raf.close();
        }
    }
}
