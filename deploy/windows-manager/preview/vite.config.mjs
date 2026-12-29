import {defineConfig} from "vite"
import vue from "@vitejs/plugin-vue"
export default defineConfig({
 root:"ui",base:"./",plugins:[vue()],
 build:{outDir:"../web",emptyOutDir:true,target:["safari15","chrome99"],modulePreload:false}
})
