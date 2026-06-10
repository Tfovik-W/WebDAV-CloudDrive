package com.clouddrive.vfs.repository;

import com.clouddrive.vfs.model.MountConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface MountConfigRepository extends JpaRepository<MountConfig, Long> {
    // 根据挂载路径查找配置，以便快速路由
    MountConfig findByMountPath(String mountPath);
}
