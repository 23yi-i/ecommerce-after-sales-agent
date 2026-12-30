import { defineConfig } from 'vite'
export default defineConfig({
  server: { host: '127.0.0.1', proxy: { '/agent': 'http://127.0.0.1:8765', '/api': 'http://127.0.0.1:8080' } },
  preview: { host: '127.0.0.1', proxy: { '/agent': 'http://127.0.0.1:8765', '/api': 'http://127.0.0.1:8080' } },
})
