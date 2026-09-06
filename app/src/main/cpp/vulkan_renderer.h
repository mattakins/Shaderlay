#pragma once

#define VK_USE_PLATFORM_ANDROID_KHR 1

#include <android/asset_manager.h>
#include <android/native_window.h>
#include <vulkan/vulkan.h>

#include <cstdint>
#include <vector>

namespace Shaderlay {

class VulkanRenderer {
public:
    VulkanRenderer() = default;
    ~VulkanRenderer();

    VulkanRenderer(const VulkanRenderer&) = delete;
    VulkanRenderer& operator=(const VulkanRenderer&) = delete;

    static bool IsSupported();

    bool Initialize(AAssetManager* assetManager, ANativeWindow* window);
    bool DrawFrame(std::int32_t effect, float opacity, float timeSeconds);
    bool RecreateSwapchain();

private:
    bool CreateInstance();
    bool CreateSurface();
    bool PickPhysicalDevice();
    bool CreateDevice();
    bool CreateCommandPool();
    bool CreateSwapchainResources();
    bool CreateSwapchain();
    bool CreateImageViews();
    bool CreateRenderPass();
    bool CreatePipeline();
    bool CreateFramebuffers();
    bool AllocateCommandBuffers();
    bool CreateSyncObjects();
    bool RecordCommandBuffer(
        std::uint32_t imageIndex,
        std::int32_t effect,
        float opacity,
        float timeSeconds
    );

    void CleanupSwapchain();
    void Cleanup();

    AAssetManager* assetManager_ = nullptr;
    ANativeWindow* window_ = nullptr;

    VkInstance instance_ = VK_NULL_HANDLE;
    VkSurfaceKHR surface_ = VK_NULL_HANDLE;
    VkPhysicalDevice physicalDevice_ = VK_NULL_HANDLE;
    VkDevice device_ = VK_NULL_HANDLE;
    std::uint32_t queueFamilyIndex_ = 0;
    VkQueue queue_ = VK_NULL_HANDLE;

    VkSwapchainKHR swapchain_ = VK_NULL_HANDLE;
    VkFormat swapchainFormat_ = VK_FORMAT_UNDEFINED;
    VkExtent2D swapchainExtent_{};
    bool premultiplyAlpha_ = true;
    std::vector<VkImage> swapchainImages_;
    std::vector<VkImageView> imageViews_;
    std::vector<VkFramebuffer> framebuffers_;

    VkRenderPass renderPass_ = VK_NULL_HANDLE;
    VkPipelineLayout pipelineLayout_ = VK_NULL_HANDLE;
    VkPipeline pipeline_ = VK_NULL_HANDLE;
    VkCommandPool commandPool_ = VK_NULL_HANDLE;
    std::vector<VkCommandBuffer> commandBuffers_;

    VkSemaphore imageAvailableSemaphore_ = VK_NULL_HANDLE;
    VkSemaphore renderFinishedSemaphore_ = VK_NULL_HANDLE;
    VkFence frameFence_ = VK_NULL_HANDLE;
    bool initialized_ = false;
};

} // namespace Shaderlay
