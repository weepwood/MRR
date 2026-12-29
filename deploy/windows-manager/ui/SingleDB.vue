<script setup>
import {ref,computed,onMounted} from 'vue'
import {ArrowLeft,Database,ShieldCheck,Server,ArrowRight,DatabaseBackup,CheckCircle2,KeyRound} from 'lucide-vue-next'
const props=defineProps(['api','limited','root'])
const emit=defineEmits(['go','activity'])
const live=!!__LIVE__
const state=ref({}),error=ref(''),busy=ref(false),modal=ref(),user=ref('postgres'),password=ref('')
const step=computed(()=>state.value.ready?3:state.value.token?2:1)
const size=computed(()=>state.value.bytes?(state.value.bytes/2**30).toFixed(1)+' GiB':'—')
async function run(op){
 if(props.limited||busy.value)return
 error.value='';busy.value=true
 if(op!=='identify')emit('activity',op==='check'?'检查本机数据库':'授权专用账号')
 try{
  const pending=props.api.inspect(props.root,op,state.value.token||'',user.value,password.value)
  password.value='';modal.value?.close()
  state.value=await pending
 }catch(e){
  password.value='';state.value={database:state.value.database,port:state.value.port}
  error.value=typeof e==='string'?e:'检查未完成，请核对本机服务与权限。'
 }finally{busy.value=false;if(op!=='identify')emit('activity','')}
}
onMounted(()=>run('identify'))
</script>
<template>
<section class="single">
 <div class="heading"><button class="btn back icon" aria-label="返回配置" @click="emit('go','config')"><ArrowLeft/></button><h1>数据库管理</h1><span>{{live?'读取已保存的本机连接':'本机演练 · 示例数据'}}</span></div>
 <p class="problem" role="alert" v-if="limited||error">{{limited?'请以管理员身份载入已安装目录。':error}}</p>
 <article>
  <div class="dbHead"><div class="dbIcon"><Database/></div><div><h2>{{state.database||'本机数据库'}} <span v-if="state.checked" class="pill good">已核实主库</span></h2><p>{{state.port?'127.0.0.1:'+state.port:'等待读取配置'}} · 已有 MRR 实例</p></div>
   <button class="btn checkDB" :class="{primary:step===1}" :disabled="limited||busy" @click="run('check')"><ShieldCheck/>{{state.checked?'重新检查':'检查现有数据库'}}</button>
  </div>
  <dl><div><dt>数据库版本</dt><dd>{{state.version?'PostgreSQL '+state.version:'待检查'}}</dd></div><div><dt>业务库大小</dt><dd>{{size}}</dd></div><div><dt>客户端连接 / 上限</dt><dd>{{state.checked?state.sessions+' / '+state.max:'—'}}</dd></div></dl>
 </article>
 <article>
  <h3><Server/>接入现有数据库</h3>
  <p class="alert" v-if="state.notice" role="alert">{{state.notice}}</p>
  <div class="step" v-for="(label,i) in ['只读检查','专用账号授权','每周全量与持续日志']" :key="label">
   <CheckCircle2 v-if="step>i+1" class="pass"/><b v-else :class="{current:step===i+1}">{{i+1}}</b>
   <div><strong>{{label}}</strong>
   <p v-if="i===0">{{state.checked?'已核实版本、主库和 MRR 业务表。':'使用当前连接检查主库，不修改数据或重启服务。'}}</p>
   <p v-if="i===1">{{state.ready?'已核实本机物理复制账号及集群身份。':'首次授权需数据库管理员密码，原业务账号保持不变。'}}</p>
   <p v-if="i===2">选择备份盘和时间，确认后再开始首次全量。</p></div>
   <button v-if="i===1&&step===2" class="btn primary authorize" :disabled="limited||busy" @click="modal.showModal()"><KeyRound/>配置专用账号</button>
   <button v-if="i===2&&step===3" class="btn primary backup" :disabled="limited||busy" @click="emit('go','localVault')"><DatabaseBackup/>本机物理备份<ArrowRight/></button>
  </div>
 </article>
 <p class="note">这里不会执行首装、清空数据库或改动原有备份计划。备份整个集群前，请确认这台数据库只服务于 MRR。</p>
 <dialog ref="modal" aria-labelledby="grantTitle" @close="password=''">
  <form autocomplete="off" @submit.prevent="run('authorize')">
   <h2 id="grantTitle">授权本机备份</h2>
   <p>目标为本机 {{state.database}}。专用复制账号可读取整个集群，巡检与逻辑备份账号按需创建。不会重置现有密码。</p>
   <template v-if="live">
    <label>PostgreSQL 管理员账号<input maxlength="63" v-model.trim="user" required /></label>
    <label>管理员密码<input autocomplete="new-password" type="password" maxlength="1024" v-model="password" required /></label>
    <p>仅用于本次授权。请核对院方授权及独立备份，按提示再次确认。</p>
   </template>
   <p v-else>本机演练使用虚构账号，无需输入真实密码。</p>
   <div class="row end"><button class="btn" type="button" @click="modal.close()">取消</button><button class="btn primary" :disabled="busy">{{live?'核对并授权':'模拟授权'}}</button></div>
  </form>
 </dialog>
</section>
</template>
<style scoped>
article{margin-bottom:16px}
.dbHead,.step{display:flex;gap:16px;align-items:center;padding:20px 24px}
.dbHead .btn,.step .btn{margin-left:auto}
.dbHead h2{display:flex;align-items:center;gap:12px;overflow-wrap:anywhere;flex-wrap:wrap}
.dbIcon{display:grid;place-items:center;color:var(--blue);background:#eaf1ff;width:48px;height:48px;border-radius:12px}
.dbIcon svg{width:24px;height:24px}
p,dt{color:var(--muted);font-size:13px;line-height:1.7}
p{margin-top:4px}
dl{display:grid;grid-template-columns:repeat(3,1fr);background:#f6f9fe;padding:18px 24px;border-top:1px solid var(--line)}
dl div+div{border-left:1px solid var(--line);padding-left:24px}
dd{justify-content:flex-start;text-align:left;font-size:17px;font-weight:600;font-variant-numeric:tabular-nums}
.step+.step{border-top:1px solid var(--line)}
.step b,.pass{width:26px;height:26px;flex:none}
.step b{border-radius:50%;display:grid;place-items:center;color:var(--muted);background:var(--bg)}
.step b.current{background:#eaf1ff;color:var(--blue)}
.pass{color:#008468}
.alert{background:#fffaed;color:#924509;padding:12px 24px}
label{display:grid;gap:6px;margin:14px 0}
dialog .row{margin-top:20px}
@media(max-width:1040px){.step,.dbHead{padding:14px 16px;gap:10px}.step p{max-width:330px}dd{font-size:15px}}
</style>
