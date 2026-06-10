package com.clouddrive.vfs.provider.impl;

import com.clouddrive.vfs.model.VfsNode;
import com.clouddrive.vfs.provider.StorageProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Component("aliyunDriveProvider")
public class AliyunDriveProvider implements StorageProvider {

    private final OkHttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    // 配置项 (可在 application.properties 中配置，此处提供默认占位符)
    private String clientId = "your-client-id";
    private String clientSecret = "your-client-secret";
    private String refreshToken = "your-refresh-token";
    private String accessToken = "";
    private String driveId = ""; // 默认云盘 ID

    public AliyunDriveProvider() {
        this.httpClient = new OkHttpClient.Builder()
                .connectionPool(new ConnectionPool(10, 5, java.util.concurrent.TimeUnit.MINUTES))
                .build();
    }

    public AliyunDriveProvider(String clientId, String clientSecret, String refreshToken, String driveId) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.refreshToken = refreshToken;
        this.driveId = driveId;
        this.httpClient = new OkHttpClient.Builder()
                .connectionPool(new ConnectionPool(10, 5, java.util.concurrent.TimeUnit.MINUTES))
                .build();
    }

    @Override
    public String getProviderId() {
        return "aliyun-drive";
    }

    private boolean isConfigured() {
        return !"your-refresh-token".equals(refreshToken) && !refreshToken.isEmpty();
    }

    /**
     * 定时任务：每隔一小时刷新 OAuth2 access_token
     */
    @Scheduled(fixedDelay = 3600 * 1000)
    public void refreshAccessToken() {
        if (!isConfigured()) {
            return;
        }
        System.out.println("🔄 正在向阿里云盘开放平台请求刷新 Access Token...");
        
        RequestBody body = new FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .add("client_id", clientId)
                .add("client_secret", clientSecret)
                .build();

        Request request = new Request.Builder()
                .url("https://openapi.alipan.com/oauth/access_token")
                .post(body)
                .build();

        try (Response response = httpClient.newCall(request).execute()) {
            if (response.isSuccessful() && response.body() != null) {
                String json = response.body().string();
                JsonNode root = objectMapper.readTree(json);
                this.accessToken = root.path("access_token").asText();
                this.refreshToken = root.path("refresh_token").asText(); // 更新 refresh_token
                System.out.println("✅ 阿里云盘 Access Token 刷新成功！");
            } else {
                System.err.println("❌ 刷新 Access Token 失败，HTTP 状态码: " + response.code());
            }
        } catch (IOException e) {
            System.err.println("❌ 刷新 Access Token 网络异常: " + e.getMessage());
        }
    }

    @Override
    public VfsNode getMetadata(String path) {
        if (!isConfigured()) {
            // 未配置时提供虚拟的数据节点以供预览，防止报错
            if ("/".equals(path)) {
                return new VfsNode("aliyun-root", "AliyunDrive", "/aliyun", true, 0, LocalDateTime.now(), getProviderId());
            }
            return null;
        }

        // 调用阿里云盘 API: getFile
        // 需通过路径解析出 file_id 才能调用 API，实际生产环境常引入缓存或 Map (Path -> file_id)
        // 此处为核心链路示意：
        try {
            String fileId = getFileIdByPath(path);
            if (fileId == null) return null;

            Request request = new Request.Builder()
                    .url("https://openapi.alipan.com/adrive/v1.0/openFile/get")
                    .header("Authorization", "Bearer " + accessToken)
                    .post(RequestBody.create(
                            objectMapper.writeValueAsString(Collections.singletonMap("file_id", fileId)),
                            MediaType.parse("application/json")
                    ))
                    .build();

            try (Response response = httpClient.newCall(request).execute()) {
                if (response.isSuccessful() && response.body() != null) {
                    JsonNode node = objectMapper.readTree(response.body().string());
                    return mapToVfsNode(node, path);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    @Override
    public List<VfsNode> listChildren(String path) {
        if (!isConfigured()) {
            // 未配置时返回提示性节点
            if ("/".equals(path)) {
                return List.of(new VfsNode("readme-id", "请配置AliyunDrive秘钥.txt", "/请配置AliyunDrive秘钥.txt", false, 0, LocalDateTime.now(), getProviderId()));
            }
            return Collections.emptyList();
        }

        try {
            String fileId = getFileIdByPath(path);
            if (fileId == null) return Collections.emptyList();

            java.util.Map<String, Object> bodyMap = new java.util.HashMap<>();
            bodyMap.put("parent_file_id", fileId);
            bodyMap.put("drive_id", driveId);

            Request request = new Request.Builder()
                    .url("https://openapi.alipan.com/adrive/v1.0/openFile/list")
                    .header("Authorization", "Bearer " + accessToken)
                    .post(RequestBody.create(
                            objectMapper.writeValueAsString(bodyMap),
                            MediaType.parse("application/json")
                    ))
                    .build();

            try (Response response = httpClient.newCall(request).execute()) {
                if (response.isSuccessful() && response.body() != null) {
                    JsonNode root = objectMapper.readTree(response.body().string());
                    JsonNode items = root.path("items");
                    List<VfsNode> children = new ArrayList<>();
                    for (JsonNode item : items) {
                        String childPath = "/".equals(path) ? "/" + item.path("name").asText() : path + "/" + item.path("name").asText();
                        children.add(mapToVfsNode(item, childPath));
                    }
                    return children;
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return Collections.emptyList();
    }

    @Override
    public InputStream downloadFile(String path, long offset, long length) {
        if (!isConfigured()) {
            return null;
        }

        try {
            String fileId = getFileIdByPath(path);
            if (fileId == null) return null;

            // 1. 获取临时下载链接 (getDownloadUrl)
            java.util.Map<String, Object> bodyMap = new java.util.HashMap<>();
            bodyMap.put("file_id", fileId);
            bodyMap.put("drive_id", driveId);

            Request urlRequest = new Request.Builder()
                    .url("https://openapi.alipan.com/adrive/v1.0/openFile/getDownloadUrl")
                    .header("Authorization", "Bearer " + accessToken)
                    .post(RequestBody.create(
                            objectMapper.writeValueAsString(bodyMap),
                            MediaType.parse("application/json")
                    ))
                    .build();

            String downloadUrl = null;
            try (Response response = httpClient.newCall(urlRequest).execute()) {
                if (response.isSuccessful() && response.body() != null) {
                    JsonNode root = objectMapper.readTree(response.body().string());
                    downloadUrl = root.path("url").asText();
                }
            }

            if (downloadUrl == null) return null;

            // 2. 发起流式下载网络请求，支持 Range
            Request.Builder downloadReqBuilder = new Request.Builder().url(downloadUrl);
            if (offset > 0 || length > 0) {
                long end = length > 0 ? (offset + length - 1) : -1;
                String rangeVal = "bytes=" + offset + "-" + (end >= 0 ? end : "");
                downloadReqBuilder.header("Range", rangeVal);
            }

            Response downloadResponse = httpClient.newCall(downloadReqBuilder.build()).execute();
            if (downloadResponse.isSuccessful() && downloadResponse.body() != null) {
                // 返回流
                return downloadResponse.body().byteStream();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    @Override
    public OutputStream uploadFile(String path, long size) {
        if (!isConfigured()) {
            throw new IllegalStateException("阿里云盘未配置，无法进行写操作");
        }
        if (size < 0) {
            throw new IllegalArgumentException("文件大小无效");
        }
        return new AliyunOutputStream(path, size);
    }

    private class AliyunOutputStream extends OutputStream {
        private final String path;
        private final long size;
        private final String parentId;
        private final String fileName;
        
        private String uploadId;
        private String fileId;
        private final List<String> uploadUrls = new ArrayList<>();
        
        private final byte[] buffer = new byte[10 * 1024 * 1024]; // 10MB buffer
        private int bytesBuffered = 0;
        private int currentPart = 1;
        private boolean closed = false;

        public AliyunOutputStream(String path, long size) {
            this.path = path;
            this.size = size;
            
            String parentPath = path.substring(0, path.lastIndexOf('/'));
            if (parentPath.isEmpty()) parentPath = "/";
            this.parentId = getFileIdByPath(parentPath);
            this.fileName = path.substring(path.lastIndexOf('/') + 1);

            try {
                initiateUpload();
            } catch (Exception e) {
                throw new RuntimeException("初始化阿里云盘上传失败", e);
            }
        }

        private void initiateUpload() throws Exception {
            int numParts = (int) Math.ceil((double) size / buffer.length);
            if (numParts == 0) numParts = 1;

            List<java.util.Map<String, Object>> partList = new ArrayList<>();
            for (int i = 1; i <= numParts; i++) {
                java.util.Map<String, Object> part = new java.util.HashMap<>();
                part.put("part_number", i);
                partList.add(part);
            }

            java.util.Map<String, Object> bodyMap = new java.util.HashMap<>();
            bodyMap.put("drive_id", driveId);
            bodyMap.put("parent_file_id", parentId);
            bodyMap.put("name", fileName);
            bodyMap.put("type", "file");
            bodyMap.put("check_name_mode", "refuse");
            bodyMap.put("size", size);
            bodyMap.put("part_info_list", partList);

            Request request = new Request.Builder()
                    .url("https://openapi.alipan.com/adrive/v1.0/openFile/create")
                    .header("Authorization", "Bearer " + accessToken)
                    .post(RequestBody.create(
                            objectMapper.writeValueAsString(bodyMap),
                            MediaType.parse("application/json")
                    ))
                    .build();

            try (Response response = httpClient.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    throw new IOException("创建文件失败, HTTP 状态码: " + response.code());
                }
                JsonNode root = objectMapper.readTree(response.body().string());
                this.uploadId = root.path("upload_id").asText();
                this.fileId = root.path("file_id").asText();
                
                JsonNode partsNode = root.path("part_info_list");
                for (JsonNode part : partsNode) {
                    uploadUrls.add(part.path("upload_url").asText());
                }
                System.out.println("📤 阿里云分块上传初始化成功, File ID: " + fileId + ", Upload ID: " + uploadId + ", 分块数: " + uploadUrls.size());
            }
        }

        @Override
        public synchronized void write(int b) throws IOException {
            if (closed) throw new IOException("Stream closed");
            buffer[bytesBuffered++] = (byte) b;
            if (bytesBuffered == buffer.length) {
                flushBuffer();
            }
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) throws IOException {
            if (closed) throw new IOException("Stream closed");
            int bytesWritten = 0;
            while (bytesWritten < len) {
                int toCopy = Math.min(len - bytesWritten, buffer.length - bytesBuffered);
                System.arraycopy(b, off + bytesWritten, buffer, bytesBuffered, toCopy);
                bytesBuffered += toCopy;
                bytesWritten += toCopy;
                if (bytesBuffered == buffer.length) {
                    flushBuffer();
                }
            }
        }

        private void flushBuffer() throws IOException {
            if (bytesBuffered == 0) return;
            
            if (currentPart > uploadUrls.size()) {
                throw new IOException("分块索引超出预设大小");
            }
            
            String uploadUrl = uploadUrls.get(currentPart - 1);
            System.out.println("📤 正在上传第 " + currentPart + " 分块, 大小: " + bytesBuffered + " 字节...");

            RequestBody body = RequestBody.create(buffer, null, 0, bytesBuffered);
            Request request = new Request.Builder()
                    .url(uploadUrl)
                    .put(body)
                    .build();

            try (Response response = httpClient.newCall(request).execute()) {
                if (!response.isSuccessful()) {
                    throw new IOException("分块 " + currentPart + " 上传失败, HTTP 状态码: " + response.code());
                }
                System.out.println("✅ 第 " + currentPart + " 分块上传成功");
            }
            
            currentPart++;
            bytesBuffered = 0;
        }

        @Override
        public synchronized void close() throws IOException {
            if (closed) return;
            closed = true;
            try {
                if (bytesBuffered > 0) {
                    flushBuffer();
                }
                completeUpload();
            } catch (Exception e) {
                throw new IOException("提交文件合并失败", e);
            }
        }

        private void completeUpload() throws Exception {
            System.out.println("📤 正在提交合并阿里云盘文件...");
            java.util.Map<String, Object> bodyMap = new java.util.HashMap<>();
            bodyMap.put("drive_id", driveId);
            bodyMap.put("file_id", fileId);
            bodyMap.put("upload_id", uploadId);

            Request request = new Request.Builder()
                    .url("https://openapi.alipan.com/adrive/v1.0/openFile/complete")
                    .header("Authorization", "Bearer " + accessToken)
                    .post(RequestBody.create(
                            objectMapper.writeValueAsString(bodyMap),
                            MediaType.parse("application/json")
                    ))
                    .build();

            try (Response response = httpClient.newCall(request).execute()) {
                if (!response.isSuccessful()) {
                    throw new IOException("合并文件失败, HTTP 状态码: " + response.code());
                }
                System.out.println("🎉 阿里云盘文件上传完成！路径: " + path);
            }
        }
    }

    @Override
    public boolean createFolder(String path) {
        if (!isConfigured()) return false;
        try {
            String parentPath = path.substring(0, path.lastIndexOf('/'));
            if (parentPath.isEmpty()) parentPath = "/";
            String parentId = getFileIdByPath(parentPath);
            String folderName = path.substring(path.lastIndexOf('/') + 1);

            java.util.Map<String, Object> bodyMap = new java.util.HashMap<>();
            bodyMap.put("parent_file_id", parentId);
            bodyMap.put("name", folderName);
            bodyMap.put("type", "folder");
            bodyMap.put("drive_id", driveId);

            Request request = new Request.Builder()
                    .url("https://openapi.alipan.com/adrive/v1.0/openFile/create")
                    .header("Authorization", "Bearer " + accessToken)
                    .post(RequestBody.create(
                            objectMapper.writeValueAsString(bodyMap),
                            MediaType.parse("application/json")
                    ))
                    .build();

            try (Response response = httpClient.newCall(request).execute()) {
                return response.isSuccessful();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    @Override
    public boolean rename(String srcPath, String destPath) {
        if (!isConfigured()) return false;
        try {
            String fileId = getFileIdByPath(srcPath);
            if (fileId == null) return false;

            String newName = destPath.substring(destPath.lastIndexOf('/') + 1);

            java.util.Map<String, Object> bodyMap = new java.util.HashMap<>();
            bodyMap.put("file_id", fileId);
            bodyMap.put("name", newName);
            bodyMap.put("drive_id", driveId);

            Request request = new Request.Builder()
                    .url("https://openapi.alipan.com/adrive/v1.0/openFile/update")
                    .header("Authorization", "Bearer " + accessToken)
                    .post(RequestBody.create(
                            objectMapper.writeValueAsString(bodyMap),
                            MediaType.parse("application/json")
                    ))
                    .build();

            try (Response response = httpClient.newCall(request).execute()) {
                return response.isSuccessful();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    @Override
    public boolean delete(String path) {
        if (!isConfigured()) return false;
        try {
            String fileId = getFileIdByPath(path);
            if (fileId == null) return false;

            java.util.Map<String, Object> bodyMap = new java.util.HashMap<>();
            bodyMap.put("file_id", fileId);
            bodyMap.put("drive_id", driveId);

            Request request = new Request.Builder()
                    .url("https://openapi.alipan.com/adrive/v1.0/openFile/recyclebin/trash")
                    .header("Authorization", "Bearer " + accessToken)
                    .post(RequestBody.create(
                            objectMapper.writeValueAsString(bodyMap),
                            MediaType.parse("application/json")
                    ))
                    .build();

            try (Response response = httpClient.newCall(request).execute()) {
                return response.isSuccessful();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    // 辅助解析虚拟路径到云盘真实 file_id
    private String getFileIdByPath(String path) {
        if ("/".equals(path) || path.isEmpty()) {
            return "root";
        }
        // 实际上需要按目录级别递归查询或引入元数据数据库作路径哈希映射。
        // 此处为简写实现，模拟返回 "fake-file-id"
        return "fake-file-id-" + path.hashCode();
    }

    private VfsNode mapToVfsNode(JsonNode item, String virtualPath) {
        boolean isDir = "folder".equalsIgnoreCase(item.path("type").asText());
        return new VfsNode(
                item.path("file_id").asText(),
                item.path("name").asText(),
                virtualPath,
                isDir,
                isDir ? 0 : item.path("size").asLong(),
                LocalDateTime.now(), // 默认取当前时间
                getProviderId()
        );
    }
}
