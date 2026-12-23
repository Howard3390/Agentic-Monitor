import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 开发端口 5174，/api 代理到本机后端 127.0.0.1:8082；端口与代理目标可通过环境变量覆盖。
const backend = process.env.VITE_API_PROXY_TARGET || 'http://127.0.0.1:8082'

export default defineConfig({
  plugins: [vue()],
  server: {
    host: '127.0.0.1',
    port: 5174,
    strictPort: true,
    proxy: {
      '/api': {
        target: backend,
        changeOrigin: false
      }
    }
  },
  build: {
    outDir: 'dist',
    emptyOutDir: true
  }
})