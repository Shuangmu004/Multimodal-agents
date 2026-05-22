<template>
  <footer class="footer">
    <p>© {{ year }} AI 智能助手平台 · <a href="#">用户协议</a> · <a href="#">隐私政策</a></p>
  </footer>
</template>

<script setup>
import { computed } from 'vue'
const year = computed(() => new Date().getFullYear())
</script>

<style scoped>
.footer {
  text-align: center;
  padding: 16px;
  font-size: 12px;
  color: #9aa0a6;
  border-top: 1px solid #e3e3e3;
}
.footer a { color: #9aa0a6; text-decoration: underline; }
.footer a:hover { color: #1f1f1f; }
</style>
