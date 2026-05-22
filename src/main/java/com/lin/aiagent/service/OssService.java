package com.lin.aiagent.service;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URL;
import java.util.Date;
import java.util.UUID;

/**
 * 阿里云 OSS 预签名 URL 服务。
 * 生成前端直传用的 PUT 预签名 URL，以及对应的公共访问 URL。
 * 这样图片流量完全走 OSS，不占用后端服务器带宽。
 */
@Service
@Slf4j
public class OssService {

    @Value("${aliyun.oss.endpoint}")
    private String endpoint;

    @Value("${aliyun.oss.access-key-id}")
    private String accessKeyId;

    @Value("${aliyun.oss.access-key-secret}")
    private String accessKeySecret;

    @Value("${aliyun.oss.bucket-name}")
    private String bucketName;

    @Value("${aliyun.oss.presigned-expire-seconds:600}")
    private int presignedExpireSeconds;

    /**
     * 生成预签名上传 URL。
     *
     * @param originalFileName 原始文件名（用于提取后缀）
     * @return OssPresignedResult 包含 uploadUrl 和 accessUrl
     */
    public OssPresignedResult generatePresignedUrl(String originalFileName) {
        // 生成唯一的 OSS 对象键，防止覆盖
        String suffix = extractSuffix(originalFileName);
        String objectKey = "chat-images/" + UUID.randomUUID() + suffix;

        OSS ossClient = null;
        try {
            ossClient = new OSSClientBuilder().build(endpoint, accessKeyId, accessKeySecret);

            // 设置预签名 URL 过期时间
            Date expiration = new Date(System.currentTimeMillis() + (long) presignedExpireSeconds * 1000);

            // 构造 PUT 方法的预签名请求
            GeneratePresignedUrlRequest request = new GeneratePresignedUrlRequest(bucketName, objectKey,
                    com.aliyun.oss.HttpMethod.PUT);
            request.setExpiration(expiration);
            // 设置 Content-Type，与前端上传时的 Content-Type 需保持一致
            request.setContentType(resolveContentType(suffix));

            URL uploadUrl = ossClient.generatePresignedUrl(request);

            // 构造公共访问 URL（bucket 需已设置为公共读）
            // 格式：https://{bucket}.{endpoint-domain}/{objectKey}
            String endpointDomain = endpoint.replace("https://", "").replace("http://", "");
            String accessUrl = "https://" + bucketName + "." + endpointDomain + "/" + objectKey;

            log.info("[OSS] Generated presigned URL for objectKey={}, expire={}s", objectKey, presignedExpireSeconds);
            return new OssPresignedResult(uploadUrl.toString(), accessUrl);

        } catch (Exception e) {
            log.error("[OSS] Failed to generate presigned URL for file={}: {}", originalFileName, e.getMessage(), e);
            throw new RuntimeException("OSS 预签名 URL 生成失败: " + e.getMessage(), e);
        } finally {
            // 必须关闭 OSSClient，释放连接池资源
            if (ossClient != null) {
                ossClient.shutdown();
            }
        }
    }

    /**
     * 后端主动上传字节数组到 OSS，返回公共访问 URL。
     * 用于 PDF 生成时将外链图片转储到 OSS，保障渲染稳定性。
     */
    public String uploadBytes(byte[] data, String suffix) {
        return uploadBytes(data, suffix, resolveContentType(suffix));
    }

    public String uploadBytes(byte[] data, String suffix, String contentType) {
        String objectKey = "pdf-images/" + UUID.randomUUID() + suffix;
        OSS ossClient = null;
        try {
            ossClient = new OSSClientBuilder().build(endpoint, accessKeyId, accessKeySecret);
            String resolvedContentType = (contentType == null || contentType.isBlank())
                    ? resolveContentType(suffix)
                    : contentType;
            com.aliyun.oss.model.ObjectMetadata meta = new com.aliyun.oss.model.ObjectMetadata();
            meta.setContentType(resolvedContentType);
            meta.setContentLength(data.length);
            ossClient.putObject(bucketName, objectKey, new java.io.ByteArrayInputStream(data), meta);
            String endpointDomain = endpoint.replace("https://", "").replace("http://", "");
            String accessUrl = "https://" + bucketName + "." + endpointDomain + "/" + objectKey;
            log.info("[OSS] Uploaded {} bytes as {}", data.length, objectKey);
            return accessUrl;
        } catch (Exception e) {
            log.error("[OSS] uploadBytes failed: {}", e.getMessage());
            throw new RuntimeException("OSS 上传失败: " + e.getMessage(), e);
        } finally {
            if (ossClient != null) ossClient.shutdown();
        }
    }

    // ── 工具方法 ────────────────────────────────────────────────────

    private String extractSuffix(String fileName) {
        if (fileName == null || !fileName.contains(".")) return ".jpg";
        return fileName.substring(fileName.lastIndexOf('.'));
    }

    private String resolveContentType(String suffix) {
        return switch (suffix.toLowerCase()) {
            case ".png" -> "image/png";
            case ".gif" -> "image/gif";
            case ".webp" -> "image/webp";
            case ".bmp" -> "image/bmp";
            default -> "image/jpeg";
        };
    }

    // ── 内部结果 DTO ────────────────────────────────────────────────

    public record OssPresignedResult(String uploadUrl, String accessUrl) {}
}

