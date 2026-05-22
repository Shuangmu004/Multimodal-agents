<script setup>
</script>

<template>
  <router-view />
</template>

<style>
*, *::before, *::after {
  box-sizing: border-box;
  margin: 0;
  padding: 0;
}

html, body {
  height: 100%;
  font-family: 'Google Sans', 'Noto Sans SC', -apple-system, BlinkMacSystemFont, sans-serif;
  background: #f0f4f9;
  color: #1f1f1f;
  overflow-x: hidden;
}

#app {
  height: 100%;
}

a { text-decoration: none; color: inherit; }
button { cursor: pointer; border: none; background: none; }

::-webkit-scrollbar { width: 4px; height: 4px; }
::-webkit-scrollbar-track { background: transparent; }
::-webkit-scrollbar-thumb { background: #c4c7c5; border-radius: 4px; }
::-webkit-scrollbar-thumb:hover { background: #8e918f; }
</style>
