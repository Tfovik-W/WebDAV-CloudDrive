package com.clouddrive.vfs.model;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

@Entity
public class MountConfig {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;          // 挂载显示名称 (如: 我的本地磁盘, 阿里云盘)
    private String mountPath;     // 挂载路径前缀 (如: /local, /aliyun)
    private String providerType;  // 驱动类型: local, aliyun
    private String configJson;    // JSON 格式驱动参数 (如 rootDir 或 密钥等)
    private String status;        // 运行状态: ACTIVE, ERROR

    public MountConfig() {}

    public MountConfig(String name, String mountPath, String providerType, String configJson, String status) {
        this.name = name;
        this.mountPath = mountPath;
        this.providerType = providerType;
        this.configJson = configJson;
        this.status = status;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getMountPath() {
        return mountPath;
    }

    public void setMountPath(String mountPath) {
        this.mountPath = mountPath;
    }

    public String getProviderType() {
        return providerType;
    }

    public void setProviderType(String providerType) {
        this.providerType = providerType;
    }

    public String getConfigJson() {
        return configJson;
    }

    public void setConfigJson(String configJson) {
        this.configJson = configJson;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }
}
