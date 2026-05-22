<template>
  <ChatLayout
    title="AI 智能助手"
    placeholder="输入问题，或点击下方能力快捷发起…"
    model-label="AI"
    :history-list="[]"
    @send="goAgent"
    @new-chat="() => {}"
  >
    <div class="home-inner">
      <div class="hero">
        <div class="gemini-logo"><Sparkles :size="36"/></div>
        <h1 class="welcome">今天想做点什么？</h1>
        <p class="hero-desc">
          选择下方能力一键发起对话。长文、报告与检索结果会以<strong>结构化正文 + 参考来源</strong>在对话中呈现，便于你阅读、复制和二次整理。
        </p>
      </div>

      <section v-for="(block, bi) in HOME_FEATURE_BLOCKS" :key="bi" class="block">
        <h2 class="block-title">{{ block.title }}</h2>
        <div class="chips">
          <button
            v-for="(it, ii) in block.items"
            :key="ii"
            type="button"
            class="chip"
            :title="it.text"
            @click="goAgent(it.text)"
          >
            <span v-if="iconFor(it.iconKey)" class="chip-ic" aria-hidden="true">
              <component :is="iconFor(it.iconKey)" :size="16" :stroke-width="1.75" class="chip-svg" />
            </span>
            <span class="chip-txt">{{ it.label }}</span>
          </button>
        </div>
      </section>

      <section class="block block--accent">
        <h2 class="block-title">心晴与情绪支持</h2>
        <p class="block-hint">独立会话与记忆，与超级智能体历史分开</p>
        <button type="button" class="xinqing-btn" @click="router.push('/xinqing')">
          <Heart :size="17" :stroke-width="1.75" class="xinqing-ic" aria-hidden="true" />
          打开心晴助手
        </button>
      </section>

      <p class="foot-note">更多示例可在「超级智能体」空对话页的快捷句中继续体验。</p>
    </div>
  </ChatLayout>
</template>

<script setup>
import { useRouter } from 'vue-router'
import { Sparkles, Heart } from 'lucide-vue-next'
import ChatLayout from '@/shared/components/chat/ChatLayout.vue'
import { HOME_FEATURE_BLOCKS } from '@/config/quickActions'
import { getQuickIconComponent } from '@/config/quickActionIcons'

const router = useRouter()
const iconFor = (key) => getQuickIconComponent(key)
const goAgent = (text) => {
  if (!text) return
  sessionStorage.setItem('initMsg', text)
  router.push('/super-agent')
}
</script>

<style scoped>
.home-inner {
  max-width: 800px;
  margin: 0 auto;
  padding: 24px 20px 180px;
  text-align: left;
}
.hero {
  text-align: center;
  margin-bottom: 28px;
}
.gemini-logo {
  width: 64px; height: 64px;
  border-radius: 50%;
  background: linear-gradient(135deg, #8c4fff, #0085ff);
  display: flex; align-items: center; justify-content: center;
  color: white;
  margin: 0 auto 16px;
  box-shadow: 0 4px 20px rgba(140, 79, 255, 0.22);
}
.welcome {
  font-size: 24px;
  font-weight: 600;
  color: #1f1f1f;
  margin-bottom: 10px;
  background: linear-gradient(135deg, #6b21a8, #2563eb);
  -webkit-background-clip: text;
  -webkit-text-fill-color: transparent;
  background-clip: text;
}
.hero-desc {
  font-size: 13.5px;
  line-height: 1.65;
  color: #5f6368;
  max-width: 560px;
  margin: 0 auto;
}
.hero-desc strong { color: #3c4043; font-weight: 600; }
.block { margin-bottom: 26px; }
.block-title {
  font-size: 14px;
  font-weight: 600;
  color: #1f1f1f;
  margin-bottom: 10px;
  letter-spacing: 0.02em;
}
.block-hint { font-size: 12.5px; color: #5f6368; margin: -4px 0 12px; }
.chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.chip {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 9px 14px;
  background: #f0f4f9;
  border: 1px solid transparent;
  border-radius: 22px;
  font-size: 13px;
  color: #1f1f1f;
  cursor: pointer;
  text-align: left;
  transition: background 0.15s, border-color 0.15s, box-shadow 0.15s;
  max-width: 100%;
}
.chip:hover {
  background: #e8f0fe;
  border-color: #c5d8ff;
  box-shadow: 0 1px 4px rgba(60, 64, 67, 0.06);
}
.chip-ic {
  flex-shrink: 0;
  line-height: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: #5f6368;
}
.chip-svg { display: block; }
.xinqing-ic {
  color: #c2185b;
  flex-shrink: 0;
}
.chip-txt { line-height: 1.4; }
.block--accent {
  padding: 16px 18px;
  background: linear-gradient(135deg, #fef7f7, #f8f4ff);
  border: 1px solid #e8e0f5;
  border-radius: 14px;
}
.xinqing-btn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 10px 20px;
  background: #fff;
  border: 1px solid #e8a59850;
  border-radius: 24px;
  font-size: 14px;
  font-weight: 500;
  color: #b83280;
  cursor: pointer;
  box-shadow: 0 2px 8px rgba(180, 50, 120, 0.08);
  transition: transform 0.12s, box-shadow 0.12s;
}
.xinqing-btn:hover {
  box-shadow: 0 4px 14px rgba(180, 50, 120, 0.12);
  transform: translateY(-1px);
}
.foot-note {
  font-size: 12px;
  color: #9aa0a6;
  text-align: center;
  margin-top: 8px;
}
</style>
