import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

const api = 'http://localhost:8080'

export default defineConfig({
  plugins: [react()],
  build: {
    // Where Gradle picks them up.
    outDir: 'build/pages',
    // The API lets the pages load files of their own, but nothing that is written into another file.
    assetsInlineLimit: 0,
  },
  server: {
    // The pages ask their own address for everything. While they are worked on, that is not the API's.
    proxy: { '/website': api, '/oauth2': api, '/login': api },
  },
})
