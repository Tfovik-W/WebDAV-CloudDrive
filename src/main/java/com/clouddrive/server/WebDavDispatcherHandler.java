package com.clouddrive.server;

import com.clouddrive.vfs.model.VfsNode;
import com.clouddrive.vfs.provider.StorageProvider;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.*;
import io.netty.util.AttributeKey;
import io.netty.util.CharsetUtil;
import io.netty.util.ReferenceCountUtil;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

import static io.netty.handler.codec.http.HttpHeaderNames.*;
import static io.netty.handler.codec.http.HttpHeaderValues.CLOSE;
import static io.netty.handler.codec.http.HttpHeaderValues.KEEP_ALIVE;
import static io.netty.handler.codec.http.HttpResponseStatus.*;
import static io.netty.handler.codec.http.HttpVersion.HTTP_1_1;

@Component
@ChannelHandler.Sharable
public class WebDavDispatcherHandler extends SimpleChannelInboundHandler<HttpObject> {

    private final StorageProvider storageProvider;

    // 用于传输大文件 PUT 上传的队列属性键
    private static final AttributeKey<LinkedBlockingQueue<HttpContent>> PUT_QUEUE = AttributeKey.valueOf("PUT_QUEUE");

    public WebDavDispatcherHandler(StorageProvider storageProvider) {
        this.storageProvider = storageProvider;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, HttpObject msg) throws Exception {
        if (msg instanceof HttpRequest request) {
            // 增加引用计数以防止异步执行前被释放
            if (request instanceof FullHttpRequest fullReq) {
                fullReq.retain();
            }
            WebDavServer.VIRTUAL_EXECUTOR.submit(() -> {
                try {
                    handleRequest(ctx, request);
                } catch (Exception e) {
                    e.printStackTrace();
                    sendErrorResponse(ctx, INTERNAL_SERVER_ERROR);
                } finally {
                    if (request instanceof FullHttpRequest fullReq) {
                        ReferenceCountUtil.release(fullReq);
                    }
                }
            });
        } else if (msg instanceof HttpContent content) {
            // 针对非聚合的 PUT 请求，直接将数据块投递进虚拟线程消费队列
            LinkedBlockingQueue<HttpContent> queue = ctx.channel().attr(PUT_QUEUE).get();
            if (queue != null) {
                content.retain();
                queue.put(content);
            }
        }
    }

    private void handleRequest(ChannelHandlerContext ctx, HttpRequest request) throws Exception {
        String method = request.method().name();
        String uriPath = decodePath(request.uri());
        System.out.println("📥 WebDAV 收到请求: [" + method + "] " + uriPath);

        // 1. OPTIONS 预检请求 (挂载最关键的一步，告知客户端支持的 WebDAV 特性)
        if (HttpMethod.OPTIONS.equals(request.method())) {
            HttpResponse response = new DefaultHttpResponse(HTTP_1_1, OK);
            response.headers().set("DAV", "1, 2");
            response.headers().set("Allow", "OPTIONS, PROPFIND, GET, HEAD, PUT, DELETE, MKCOL, MOVE, COPY, LOCK, UNLOCK");
            response.headers().set("MS-Author-Via", "DAV");
            response.headers().set(CONTENT_LENGTH, 0);
            sendResponse(ctx, request, response);
            return;
        }

        // 2. PROPFIND 查询文件树与属性
        if ("PROPFIND".equalsIgnoreCase(method)) {
            VfsNode self = storageProvider.getMetadata(uriPath);
            if (self == null) {
                sendErrorResponse(ctx, NOT_FOUND);
                return;
            }

            String depthHeader = request.headers().get("Depth", "1");
            List<VfsNode> nodes = new ArrayList<>();
            nodes.add(self);

            if ("1".equals(depthHeader) && self.isDirectory()) {
                nodes.addAll(storageProvider.listChildren(uriPath));
            }

            String xml = WebDavXmlBuilder.buildMultiStatus(nodes);
            ByteBuf body = Unpooled.copiedBuffer(xml, CharsetUtil.UTF_8);

            FullHttpResponse response = new DefaultFullHttpResponse(HTTP_1_1, new HttpResponseStatus(207, "Multi-Status"), body);
            response.headers().set(CONTENT_TYPE, "application/xml; charset=utf-8");
            response.headers().set(CONTENT_LENGTH, body.readableBytes());
            sendResponse(ctx, request, response);
            return;
        }

        // 3. GET / HEAD 下载文件 / 校验文件大小及范围
        if (HttpMethod.GET.equals(request.method()) || HttpMethod.HEAD.equals(request.method())) {
            VfsNode self = storageProvider.getMetadata(uriPath);
            if (self == null) {
                sendErrorResponse(ctx, NOT_FOUND);
                return;
            }

            if (self.isDirectory()) {
                // 如果是目录，返回一个漂亮的 HTML 列表以方便浏览器直接访问
                String html = buildDirectoryHtml(self, storageProvider.listChildren(uriPath));
                ByteBuf body = Unpooled.copiedBuffer(html, CharsetUtil.UTF_8);
                FullHttpResponse response = new DefaultFullHttpResponse(HTTP_1_1, OK, body);
                response.headers().set(CONTENT_TYPE, "text/html; charset=utf-8");
                response.headers().set(CONTENT_LENGTH, body.readableBytes());
                sendResponse(ctx, request, response);
                return;
            }

            // 解析 HTTP Range 头 (分块断点续传/音视频快进退的关键)
            long fileLength = self.size();
            long start = 0;
            long end = fileLength - 1;
            boolean isPartial = false;

            String rangeHeader = request.headers().get(RANGE);
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                String rangeValue = rangeHeader.substring(6).trim();
                try {
                    int dashIdx = rangeValue.indexOf('-');
                    if (dashIdx == 0) {
                        long last = Long.parseLong(rangeValue.substring(1));
                        start = Math.max(0, fileLength - last);
                    } else if (dashIdx == rangeValue.length() - 1) {
                        start = Long.parseLong(rangeValue.substring(0, dashIdx));
                    } else {
                        start = Long.parseLong(rangeValue.substring(0, dashIdx));
                        end = Long.parseLong(rangeValue.substring(dashIdx + 1));
                    }
                    if (start < fileLength && start <= end) {
                        end = Math.min(end, fileLength - 1);
                        isPartial = true;
                    }
                } catch (NumberFormatException e) {
                    // 忽略异常，按完整文件传输
                }
            }

            long contentLength = isPartial ? (end - start + 1) : fileLength;
            HttpResponseStatus status = isPartial ? PARTIAL_CONTENT : OK;

            HttpResponse response = new DefaultHttpResponse(HTTP_1_1, status);
            response.headers().set(CONTENT_TYPE, "application/octet-stream");
            response.headers().set(ACCEPT_RANGES, "bytes");
            response.headers().set(CONTENT_LENGTH, contentLength);

            if (isPartial) {
                response.headers().set(CONTENT_RANGE, "bytes " + start + "-" + end + "/" + fileLength);
            }

            // 如果是 HEAD 请求，只返回 Header 不传输 Body
            if (HttpMethod.HEAD.equals(request.method())) {
                sendResponse(ctx, request, response);
                return;
            }

            // 写入 HTTP Headers
            sendHeaders(ctx, request, response);

            // 流式写 Body，借助 Java 21 虚拟线程做阻塞 I/O 读取，并按 32KB 分块刷盘，配合 Netty 写入
            try (InputStream in = storageProvider.downloadFile(uriPath, start, contentLength)) {
                if (in == null) {
                    sendErrorResponse(ctx, INTERNAL_SERVER_ERROR);
                    return;
                }

                byte[] buffer = new byte[32 * 1024]; // 32KB Buffer
                long remaining = contentLength;
                while (remaining > 0) {
                    int toRead = (int) Math.min(buffer.length, remaining);
                    int read = in.read(buffer, 0, toRead);
                    if (read <= 0) {
                        break;
                    }

                    // 配合 Netty 背压控制流量：若 TCP 缓冲区慢则暂停读取外部流，防止 JVM 内存崩溃 (防 OOM)
                    while (!ctx.channel().isWritable() && ctx.channel().isActive()) {
                        Thread.sleep(1);
                    }
                    if (!ctx.channel().isActive()) {
                        break;
                    }

                    ctx.writeAndFlush(new DefaultHttpContent(Unpooled.copiedBuffer(buffer, 0, read)));
                    remaining -= read;
                }
                ctx.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT);
            }
            return;
        }

        // 4. PUT 上传文件 (基于非聚合的双向数据流管道转发)
        if (HttpMethod.PUT.equals(request.method())) {
            LinkedBlockingQueue<HttpContent> queue = new LinkedBlockingQueue<>();
            ctx.channel().attr(PUT_QUEUE).set(queue);
            long size = HttpUtil.getContentLength(request, -1L);

            // 在虚拟线程池执行管道读取与云存储上传写流
            WebDavServer.VIRTUAL_EXECUTOR.submit(() -> {
                try (OutputStream out = storageProvider.uploadFile(uriPath, size)) {
                    // 支持 100-continue 预检
                    if (HttpUtil.is100ContinueExpected(request)) {
                        ctx.writeAndFlush(new DefaultFullHttpResponse(HTTP_1_1, CONTINUE));
                    }

                    while (true) {
                        HttpContent chunk = queue.take(); // 阻塞等待 Netty EventLoop 推入数据块
                        try {
                            ByteBuf content = chunk.content();
                            int readable = content.readableBytes();
                            if (readable > 0) {
                                byte[] bytes = new byte[readable];
                                content.readBytes(bytes);
                                out.write(bytes);
                            }
                            if (chunk instanceof LastHttpContent) {
                                break;
                            }
                        } finally {
                            chunk.release();
                        }
                    }

                    // 文件流写完，返回 201 Created 状态码
                    FullHttpResponse response = new DefaultFullHttpResponse(HTTP_1_1, CREATED);
                    response.headers().set(CONTENT_LENGTH, 0);
                    sendResponse(ctx, request, response);
                } catch (Exception e) {
                    e.printStackTrace();
                    sendErrorResponse(ctx, INTERNAL_SERVER_ERROR);
                } finally {
                    ctx.channel().attr(PUT_QUEUE).set(null);
                }
            });
            return;
        }

        // 5. DELETE 删除资源
        if (HttpMethod.DELETE.equals(request.method())) {
            boolean success = storageProvider.delete(uriPath);
            if (success) {
                HttpResponse response = new DefaultHttpResponse(HTTP_1_1, NO_CONTENT);
                response.headers().set(CONTENT_LENGTH, 0);
                sendResponse(ctx, request, response);
            } else {
                sendErrorResponse(ctx, NOT_FOUND);
            }
            return;
        }

        // 6. MKCOL 创建文件夹
        if ("MKCOL".equalsIgnoreCase(method)) {
            boolean success = storageProvider.createFolder(uriPath);
            if (success) {
                HttpResponse response = new DefaultHttpResponse(HTTP_1_1, CREATED);
                response.headers().set(CONTENT_LENGTH, 0);
                sendResponse(ctx, request, response);
            } else {
                sendErrorResponse(ctx, METHOD_NOT_ALLOWED);
            }
            return;
        }

        // 7. MOVE 移动或重命名
        if ("MOVE".equalsIgnoreCase(method)) {
            String destinationHeader = request.headers().get("Destination");
            if (destinationHeader == null) {
                sendErrorResponse(ctx, BAD_REQUEST);
                return;
            }

            URI destUri = new URI(destinationHeader);
            String destPath = decodePath(destUri.getPath());

            boolean success = storageProvider.rename(uriPath, destPath);
            if (success) {
                HttpResponse response = new DefaultHttpResponse(HTTP_1_1, CREATED);
                response.headers().set(CONTENT_LENGTH, 0);
                sendResponse(ctx, request, response);
            } else {
                sendErrorResponse(ctx, NOT_FOUND);
            }
            return;
        }

        // 8. LOCK 锁支持 (兼容 Finder 和 Microsoft Office 的虚假锁定)
        if ("LOCK".equalsIgnoreCase(method)) {
            String xml = "<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n" +
                    "<D:prop xmlns:D=\"DAV:\">\n" +
                    "  <D:lockdiscovery>\n" +
                    "    <D:activelock>\n" +
                    "      <D:locktype><D:write/></D:locktype>\n" +
                    "      <D:lockscope><D:exclusive/></D:lockscope>\n" +
                    "      <D:depth>Infinity</D:depth>\n" +
                    "      <D:owner><D:href>owner</D:href></D:owner>\n" +
                    "      <D:timeout>Second-3600</D:timeout>\n" +
                    "      <D:locktoken><D:href>opaquelocktoken:fake-lock-token</D:href></D:locktoken>\n" +
                    "      <D:lockroot><D:href>" + uriPath + "</D:href></D:lockroot>\n" +
                    "    </D:activelock>\n" +
                    "  </D:lockdiscovery>\n" +
                    "</D:prop>\n";
            ByteBuf body = Unpooled.copiedBuffer(xml, CharsetUtil.UTF_8);
            FullHttpResponse response = new DefaultFullHttpResponse(HTTP_1_1, OK, body);
            response.headers().set(CONTENT_TYPE, "application/xml; charset=utf-8");
            response.headers().set(CONTENT_LENGTH, body.readableBytes());
            response.headers().set("Lock-Token", "<opaquelocktoken:fake-lock-token>");
            sendResponse(ctx, request, response);
            return;
        }

        // 9. UNLOCK 解锁支持
        if ("UNLOCK".equalsIgnoreCase(method)) {
            HttpResponse response = new DefaultHttpResponse(HTTP_1_1, NO_CONTENT);
            response.headers().set(CONTENT_LENGTH, 0);
            sendResponse(ctx, request, response);
            return;
        }

        // 不支持的方法
        sendErrorResponse(ctx, NOT_IMPLEMENTED);
    }

    private void sendHeaders(ChannelHandlerContext ctx, HttpRequest request, HttpResponse response) {
        if (HttpUtil.isKeepAlive(request)) {
            response.headers().set(CONNECTION, KEEP_ALIVE);
            ctx.write(response);
        } else {
            response.headers().set(CONNECTION, CLOSE);
            ctx.write(response);
        }
    }

    private void sendResponse(ChannelHandlerContext ctx, HttpRequest request, HttpResponse response) {
        if (HttpUtil.isKeepAlive(request)) {
            response.headers().set(CONNECTION, KEEP_ALIVE);
            ctx.writeAndFlush(response);
        } else {
            response.headers().set(CONNECTION, CLOSE);
            ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
        }
    }

    private void sendErrorResponse(ChannelHandlerContext ctx, HttpResponseStatus status) {
        FullHttpResponse response = new DefaultFullHttpResponse(
                HTTP_1_1, status, Unpooled.copiedBuffer("Error: " + status.toString(), CharsetUtil.UTF_8));
        response.headers().set(CONTENT_TYPE, "text/plain; charset=UTF-8");
        response.headers().set(CONTENT_LENGTH, response.content().readableBytes());
        ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
    }

    private String decodePath(String uri) throws Exception {
        String decoded = URLDecoder.decode(uri, StandardCharsets.UTF_8);
        int queryIdx = decoded.indexOf('?');
        if (queryIdx != -1) {
            decoded = decoded.substring(0, queryIdx);
        }
        return decoded;
    }

    private String buildDirectoryHtml(VfsNode dir, List<VfsNode> children) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>Index of ").append(dir.path()).append("</title>");
        sb.append("<style>body{font-family: 'Segoe UI', Inter, sans-serif; background-color: #0f172a; color: #f1f5f9; padding: 2rem;} ");
        sb.append("h1{font-weight: 600; font-size: 1.8rem; margin-bottom: 1.5rem; color: #38bdf8;} ");
        sb.append("table{width: 100%; border-collapse: collapse; margin-top: 1rem; background: #1e293b; border-radius: 8px; overflow: hidden; box-shadow: 0 4px 6px -1px rgb(0 0 0 / 0.1);} ");
        sb.append("th, td{text-align: left; padding: 0.8rem 1.2rem;} ");
        sb.append("th{background-color: #334155; color: #38bdf8; font-weight: 500;} ");
        sb.append("tr:nth-child(even){background-color: #1e293b;} tr:hover{background-color: #475569;} ");
        sb.append("a{color: #38bdf8; text-decoration: none;} a:hover{text-decoration: underline;} ");
        sb.append(".dir{font-weight: bold; color: #a855f7;} ");
        sb.append("</style></head><body>");
        sb.append("<h1>Index of ").append(dir.path()).append("</h1>");
        sb.append("<table><thead><tr><th>Name</th><th>Size (Bytes)</th><th>Last Modified</th></tr></thead><tbody>");
        
        if (!"/".equals(dir.path())) {
            String parentPath = dir.path().substring(0, dir.path().lastIndexOf('/'));
            if (parentPath.isEmpty()) parentPath = "/";
            sb.append("<tr><td><a href=\"").append(parentPath).append("\">..</a></td><td>-</td><td>-</td></tr>");
        }

        for (VfsNode child : children) {
            String iconClass = child.isDirectory() ? "class=\"dir\"" : "";
            sb.append("<tr>");
            sb.append("<td><a ").append(iconClass).append(" href=\"").append(child.path()).append("\">").append(child.name()).append("</a></td>");
            sb.append("<td>").append(child.isDirectory() ? "-" : child.size()).append("</td>");
            sb.append("<td>").append(child.lastModified()).append("</td>");
            sb.append("</tr>");
        }
        sb.append("</tbody></table></body></html>");
        return sb.toString();
    }
}
