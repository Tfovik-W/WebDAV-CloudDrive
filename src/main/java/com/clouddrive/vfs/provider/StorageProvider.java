package com.clouddrive.vfs.provider;

import com.clouddrive.vfs.model.VfsNode;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

public interface StorageProvider {
    
    /**
     * 获取驱动唯一标识
     */
    String getProviderId();

    /**
     * 获取指定路径的节点元数据
     */
    VfsNode getMetadata(String path);

    /**
     * 获取目录下的所有子节点
     */
    List<VfsNode> listChildren(String path);

    /**
     * 获取文件下载输入流
     * @param path 文件路径
     * @param offset 断点续传的起始偏移量
     * @param length 需要读取的长度 (-1 表示读取到文件末尾)
     * @return 阻塞式输入流
     */
    InputStream downloadFile(String path, long offset, long length);

    /**
     * 获取文件写入输出流 (用于上传)
     * @param path 文件路径
     * @param size 文件大小 (字节，用于云端计算分块数量)
     * @return 用于写入文件的输出流
     */
    OutputStream uploadFile(String path, long size);

    /**
     * 创建文件夹
     * @param path 文件夹路径
     * @return 是否创建成功
     */
    boolean createFolder(String path);

    /**
     * 重命名或移动文件或文件夹
     * @param srcPath 原始路径
     * @param destPath 目标路径
     * @return 是否成功
     */
    boolean rename(String srcPath, String destPath);

    /**
     * 删除文件或文件夹
     * @param path 路径
     * @return 是否删除成功
     */
    boolean delete(String path);
}
