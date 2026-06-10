# WebDAV-CloudDrive (高性能多云存储协议聚合网盘引擎)

WebDAV-CloudDrive 是一款基于 **Java 21 虚拟线程 (Virtual Threads)** 与 **Netty 4.1 异步事件驱动网络库** 研发的高性能、低内存占用的多云聚合网盘引擎。它将各大公有云（如阿里云盘）以及本地物理存储的底层 API 统一抽象、转化为符合 RFC 4918 规范的标准 WebDAV 协议。

用户可以使用任何标准的 WebDAV 客户端（如 Windows 资源管理器、RaiDrive、macOS Finder、Infuse 等）将分散的网盘直接挂载为本地磁盘，实现无缝文件读写与高速流式多媒体播放。

---

## ✨ 核心技术亮点

### 1. Java 21 虚拟线程与 Netty 整合
为了在遇到网络 I/O 阻塞（例如请求云端接口）时能处理海量并发请求，系统在 Netty 事件循环层捕获请求后，直接交由虚拟线程池 (`VIRTUAL_EXECUTOR`) 异步调度处理。虚拟线程开销极小且遇到阻塞会自动挂起让出底层 OS 线程，完美消除传统阻塞式 Tomcat 容器在高吞吐量下的线程饥饿与挂死隐患。

### 2. PUT 流式管道大文件上传 (防 OOM 机制)
针对 GB 级大文件上传，系统通过动态拦截机制，在收到 `PUT` 请求头时**动态从 pipeline 中卸载 HTTP 实体聚合器 (`HttpObjectAggregator`)**。数据流以分包形式流式接收，并在虚拟线程中采用“生产者-消费者队列”将 TCP 数据包缓冲写入到底层驱动的 `OutputStream` 中。内存占用始终平稳保持在几百 KB 级别，彻底免除 OOM 崩溃之忧。

### 3. GET 下载流量背压控制 (Backpressure)
在流式下发大文件时，系统会定时检查 Netty 信道的可写状态。若客户端网络较慢导致 TCP 滑动窗口积压，虚拟线程将暂停从底层存储介质（如阿里云 OSS 或本地磁盘）读取数据，等待信道空闲后继续推送，实现了完善的流量背压机制，保证了系统内存开销的恒定。

### 4. Caffeine 级联缓存与防击穿设计
内置多级本地元数据与子节点列表高速缓存（基于 Caffeine）。对于读取高频的 WebDAV `PROPFIND` 指令实施防击穿高并发控制，在写入/删除/重命名时自动执行父级与子级联动双向失效策略，保证了数据强一致性的同时避免高频接口请求拖垮云端 API。

---

## 🏗️ 架构组成与路由引擎

*   **动态前缀最长匹配路由** (`RoutingStorageProvider`)：路由调度中心。它从嵌入式 H2 数据库读取最新的挂载配置，管理多个挂载路由前缀（如 `/local` 映射本地磁盘，`/aliyun` 映射阿里云盘）。在文件访问时，自动解析最长路径前缀并分离子路径，将请求路由至具体网盘驱动。
*   **阿里云盘流式分块上传** (`AliyunOutputStream`)：基于阿里云盘最新 Open API，在写入时通过 10MB 本地缓冲区进行积攒。满 10MB 时触发 OkHttp 并行/串行 PUT 提交分块至阿里 OSS，流关闭 (`close`) 时向阿里服务器发送合并指令，实现秒传与稳定直读。
*   **H2 Database & JPA**：内嵌型内存数据库，免去额外数据库部署成本。提供持久化云端挂载配置的增删改查。
*   **科幻暗黑控制台** (`dashboard.html`)：基于 Vue 3 + Tailwind CSS + ECharts 实现的轻量级单页面控制台，提供挂载点管理、实时吞吐速率走势监控与系统状态大屏。

---

## 🚀 编译与运行

由于本项目深度应用了 JDK 21 的新特性，编译与运行**必须指定 JDK 21+**。

### 1. 准备本地测试目录
程序会在项目根目录下自动创建 `mounted_root` 文件夹。您可在此目录放入部分测试文件以供初始读取测试。

### 2. 构建与启动
```bash
# 编译并运行 Spring Boot 应用程序
mvn spring-boot:run
```
服务启动后，将开启两个核心服务端口：
- **WebDAV 主服务**：`http://localhost:8080/`
- **可视化控制台**：`http://localhost:8081/dashboard.html`
- **H2 数据库控制台**：`http://localhost:8081/h2-console` (JDBC URL: `jdbc:h2:mem:clouddrive`，用户名 `sa`，密码为空)

### 3. 可视化配置
访问 `http://localhost:8081/dashboard.html` 进入管理后台：
- 点击 **添加存储驱动**。
- **本地映射配置**：
  - 类型：`本地磁盘`
  - 前缀：`/local`
  - 路径：输入物理绝对路径（默认 `e:/study/code/WebDAV-CloudDrive/mounted_root`）
  - 保存并挂载。
- **阿里云盘配置**：
  - 类型：`阿里云盘`
  - 前缀：`/aliyun`
  - 填入您的 `ClientId`、`ClientSecret` 及重要认证参数 `RefreshToken`。

---

## 🔌 客户端挂载向导

系统支持所有标准 WebDAV 客户端连接（使用 `8080` 端口）：

*   **Mac Finder**：
    在 Finder 窗口按下 `Cmd + K`，在服务器地址输入 `http://localhost:8080/`。选择以 **访客 (Guest)** 身份登录即可完成加载。
*   **Windows RaiDrive**：
    添加 WebDAV 驱动。类型选择 `NAS -> WebDAV`。**取消勾选 HTTPS 安全连接**。主机填写 `localhost`，端口 `8080`，路径 `/`，账户密码选填或不填即可挂载为本地虚拟盘符。
*   **Infuse / RaiDrive 外部播放器**：
    配置服务器 IP 和 `8080` 端口，实现超低延迟 4K 蓝光影视的直接解密流式播放。

---

## 🐳 Docker 容器化部署

本项目提供了多阶段构建的 `Dockerfile`，将构建与运行解耦，生成仅 120MB 左右的 Alpine JRE 镜像：

```bash
# 构建镜像
docker build -t clouddrive:latest .

# 一键拉取并后台运行
docker run -d -p 8080:8080 -p 8081:8081 -v /path/to/local/data:/app/mounted_root clouddrive:latest
```
