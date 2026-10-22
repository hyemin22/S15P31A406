import { defineConfig } from 'vite';
import { viteSingleFile } from 'vite-plugin-singlefile';
export default defineConfig({root:'planning-ui',plugins:[viteSingleFile()],base:'./',build:{outDir:'../dist',emptyOutDir:true,rollupOptions:{input:new URL('./planning-ui/mcp-app.html',import.meta.url).pathname}}});
