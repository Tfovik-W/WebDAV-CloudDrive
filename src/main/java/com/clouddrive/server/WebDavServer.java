package com.clouddrive.server;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.stream.ChunkedWriteHandler;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Component
public class WebDavServer {

    private final EventLoopGroup bossGroup = new NioEventLoopGroup(1);
    private final EventLoopGroup workerGroup = new NioEventLoopGroup();
    
    // 核心亮点：创建一个无界的虚拟线程池，专门处理高频、阻塞的第三方云盘 I/O
    public static final ExecutorService VIRTUAL_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    private final WebDavDispatcherHandler dispatcherHandler;

    public WebDavServer(WebDavDispatcherHandler dispatcherHandler) {
        this.dispatcherHandler = dispatcherHandler;
    }

    @PostConstruct
    public void start() {
        // 使用新线程启动 Netty，避免阻塞 Spring Boot 启动主线程
        Thread.ofVirtual().name("netty-starter").start(() -> {
            try {
                ServerBootstrap b = new ServerBootstrap();
                b.group(bossGroup, workerGroup)
                 .channel(NioServerSocketChannel.class)
                 .childHandler(new ChannelInitializer<SocketChannel>() {
                     @Override
                     protected void initChannel(SocketChannel ch) {
                         ch.pipeline()
                           .addLast(new HttpServerCodec()) // HTTP 编解码器
                           .addLast(new io.netty.channel.ChannelInboundHandlerAdapter() {
                               @Override
                               public void channelRead(io.netty.channel.ChannelHandlerContext ctx, Object msg) throws Exception {
                                   if (msg instanceof HttpRequest request) {
                                       if (HttpMethod.PUT.equals(request.method())) {
                                           if (ctx.pipeline().get(HttpObjectAggregator.class) != null) {
                                               ctx.pipeline().remove(HttpObjectAggregator.class);
                                           }
                                       } else {
                                           if (ctx.pipeline().get(HttpObjectAggregator.class) == null) {
                                               ctx.pipeline().addBefore(ctx.pipeline().context(dispatcherHandler).name(), "aggregator", new HttpObjectAggregator(65536));
                                           }
                                       }
                                   }
                                   super.channelRead(ctx, msg);
                               }
                           })
                           .addLast(new HttpObjectAggregator(65536)) // 聚合 HTTP 请求
                           .addLast(new ChunkedWriteHandler()) // 支持大文件流式传输的关键
                           .addLast(dispatcherHandler); // 我们的核心 WebDAV 路由处理器
                     }
                 });

                ChannelFuture f = b.bind(8080).sync();
                System.out.println("🚀 WebDAV CloudDrive 引擎已启动，监听端口: 8080");
                f.channel().closeFuture().sync();
            } catch (InterruptedException e) {
                System.err.println("WebDAV Server interrupted: " + e.getMessage());
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                System.err.println("Failed to start WebDAV Server: " + e.getMessage());
                e.printStackTrace();
            }
        });
    }

    @PreDestroy
    public void stop() {
        bossGroup.shutdownGracefully();
        workerGroup.shutdownGracefully();
        VIRTUAL_EXECUTOR.close();
        System.out.println("🛑 WebDAV CloudDrive 引擎已关闭");
    }
}
