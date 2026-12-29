import {defineConfig} from "vite"
import {fileURLToPath} from "node:url"
import vue from "@vitejs/plugin-vue"
export default defineConfig(({mode})=>({
 resolve:{alias:{'@session':fileURLToPath(new URL(mode==='mac'?'./ui/session.js':'./ui/live.js',import.meta.url))}},
 define:{__LIVE__:JSON.stringify(mode!=='mac')},
 root:"ui",base:"./",plugins:[vue()],
 build:{outDir:mode==="mac"?"../web/mac":"../web/windows",emptyOutDir:true,target:["safari15","chrome99"],modulePreload:false}
}))
