package com.threadfit.glucopilot.ai.model.runtime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 视觉探针图片的尺寸守住下限。
 *
 * <p>背景：1×1 的探针被 qwen3-vl-plus 判为
 * {@code InvalidParameter: The image length and width do not meet the model restrictions.
 * [height:1 or width:1 must be larger than 10]}，导致「模型配置正确」被报成「连通性失败」。
 * 这条用例把「探针必须大于 10×10」变成编译期之后立刻能发现的断言。
 */
class ChatModelFactoryVisionProbeTest {

    @Test
    @DisplayName("视觉探针是合法 PNG，且宽高都大于厂商下限 10 像素")
    void visionProbeIsLargeEnoughForVendorLimits() throws Exception {
        byte[] png = Base64.getDecoder().decode(ChatModelFactory.VISION_PROBE_PNG_BASE64);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));

        assertThat(image).as("探针必须是可解码的 PNG").isNotNull();
        assertThat(image.getWidth()).as("宽度必须 > 10（qwen3-vl 的硬性下限）").isGreaterThan(10);
        assertThat(image.getHeight()).as("高度必须 > 10（qwen3-vl 的硬性下限）").isGreaterThan(10);
    }

    @Test
    @DisplayName("探针图片保持在 2KB 以内：连通性测试不该产生可观的带宽")
    void visionProbeStaysSmall() {
        byte[] png = Base64.getDecoder().decode(ChatModelFactory.VISION_PROBE_PNG_BASE64);
        assertThat(png.length).isLessThan(2048);
    }
}
