package com.clouddrive.vfs.model;

import java.time.LocalDateTime;

/**
 * 虚拟文件系统节点模型 (统一屏蔽底层云盘差异)
 */
public record VfsNode(
    String id,                  // 节点全局唯一标识
    String name,                // 文件或文件夹名称 (如 "avatar.mp4")
    String path,                // 虚拟绝对路径 (如 "/aliyun/movies/avatar.mp4")
    boolean isDirectory,        // 是否为目录
    long size,                  // 文件大小 (字节，目录通常为0)
    LocalDateTime lastModified, // 最后修改时间
    String providerId           // 归属的底层存储驱动ID (如 "aliyun-01")
) {
    // 提供一个便捷的方法判断是否为文件
    public boolean isFile() {
        return !isDirectory;
    }
}
