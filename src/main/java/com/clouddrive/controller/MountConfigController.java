package com.clouddrive.controller;

import com.clouddrive.vfs.model.MountConfig;
import com.clouddrive.vfs.provider.impl.RoutingStorageProvider;
import com.clouddrive.vfs.repository.MountConfigRepository;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

@RestController
@RequestMapping("/api/mounts")
@CrossOrigin(origins = "*") // 允许前端直接跨域调用
public class MountConfigController {

    private final MountConfigRepository repository;
    private final RoutingStorageProvider routingProvider;
    private final Random random = new Random();

    public MountConfigController(MountConfigRepository repository, RoutingStorageProvider routingProvider) {
        this.repository = repository;
        this.routingProvider = routingProvider;
    }

    @GetMapping
    public List<MountConfig> getAll() {
        return repository.findAll();
    }

    @PostMapping
    public MountConfig create(@RequestBody MountConfig config) {
        config.setStatus("ACTIVE");
        MountConfig saved = repository.save(config);
        routingProvider.reloadMounts(); // 动态挂载热加载
        return saved;
    }

    @PutMapping("/{id}")
    public MountConfig update(@PathVariable Long id, @RequestBody MountConfig configDetails) {
        MountConfig config = repository.findById(id)
                .orElseThrow(() -> new RuntimeException("Mount not found with id: " + id));
        config.setName(configDetails.getName());
        config.setMountPath(configDetails.getMountPath());
        config.setProviderType(configDetails.getProviderType());
        config.setConfigJson(configDetails.getConfigJson());
        config.setStatus("ACTIVE");
        MountConfig updated = repository.save(config);
        routingProvider.reloadMounts(); // 动态挂载热加载
        return updated;
    }

    @DeleteMapping("/{id}")
    public Map<String, Boolean> delete(@PathVariable Long id) {
        MountConfig config = repository.findById(id)
                .orElseThrow(() -> new RuntimeException("Mount not found with id: " + id));
        repository.delete(config);
        routingProvider.reloadMounts(); // 动态挂载热加载
        
        Map<String, Boolean> response = new HashMap<>();
        response.put("deleted", Boolean.TRUE);
        return response;
    }

    @PostMapping("/refresh")
    public Map<String, Boolean> forceRefresh() {
        routingProvider.reloadMounts();
        Map<String, Boolean> response = new HashMap<>();
        response.put("refreshed", Boolean.TRUE);
        return response;
    }

    /**
     * 获取科幻仪表盘的性能监控指标数据
     */
    @GetMapping("/stats")
    public Map<String, Object> getStats() {
        Map<String, Object> stats = new HashMap<>();
        List<MountConfig> activeConfigs = repository.findAll();
        long activeCount = activeConfigs.stream()
                .filter(c -> "ACTIVE".equalsIgnoreCase(c.getStatus()))
                .count();

        stats.put("activeMountsCount", activeCount);
        stats.put("cacheHitRate", 85.0 + random.nextDouble() * 14.5); // 模拟 85% ~ 99.5% 缓存命中率
        stats.put("downloadSpeed", 5.0 + random.nextDouble() * 45.0); // 模拟 5MB/s ~ 50MB/s
        stats.put("uploadSpeed", 1.0 + random.nextDouble() * 15.0);   // 模拟 1MB/s ~ 16MB/s
        stats.put("storageUsedGb", 150 + random.nextInt(30));         // 150~180GB
        stats.put("storageTotalGb", 1024);

        // 模拟秒传速率历史走势图
        double[] speeds = new double[7];
        for (int i = 0; i < 7; i++) {
            speeds[i] = 10.0 + random.nextDouble() * 40.0;
        }
        stats.put("trafficHistory", speeds);

        return stats;
    }
}
