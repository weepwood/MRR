import {ref, shallowRef, nextTick, onBeforeUnmount, watch} from 'vue'

// A modal dialog lives in the top layer. Attach to that dialog, not to
// its scrolling form or to the inert document outside the dialog.
export function usePopup(width, height, disabled) {
 const button=ref(), panel=ref(), host=shallowRef(null)
 const expanded=ref(false), position=ref({})
 let modal=null
 function hide(focus=false){
  if(!expanded.value)return
  expanded.value=false
  document.removeEventListener('pointerdown',outside,true)
  document.removeEventListener('focusin',outside,true)
  document.removeEventListener('scroll',scrolled,true)
  window.removeEventListener('resize',place)
  window.removeEventListener('blur',blur)
  modal?.removeEventListener('close',blur)
  if(focus)button.value?.focus({preventScroll:true})
 }
 const blur=()=>hide()
 function outside(e){
  if(!button.value?.contains(e.target)&&!panel.value?.contains(e.target))hide()
 }
 function scrolled(e){
  if(!panel.value?.contains(e.target))hide()
 }
 function place(){
  if(!button.value||!expanded.value)return
  const r=button.value.getBoundingClientRect(), gap=6, edge=10
  const below=innerHeight-r.bottom-edge-gap, above=r.top-edge-gap
  const up=below<height()&&above>below
  const w=Math.min(innerWidth-edge*2,Math.max(width,r.width))
  const x=r.left+w>innerWidth-edge?r.right-w:r.left
  position.value={
   width:w+'px',left:Math.max(edge,Math.min(x,innerWidth-edge-w))+'px',
   maxHeight:Math.max(0,up?above:below)+'px',
   top:up?'auto':r.bottom+gap+'px',
   bottom:up?innerHeight-r.top+gap+'px':'auto'
  }
 }
 async function show(){
  if(expanded.value||disabled())return false
  modal=button.value.closest('dialog')
  host.value=modal||document.body
  expanded.value=true
  place()
  document.addEventListener('pointerdown',outside,true)
  document.addEventListener('focusin',outside,true)
  document.addEventListener('scroll',scrolled,true)
  window.addEventListener('resize',place)
  window.addEventListener('blur',blur)
  modal?.addEventListener('close',blur)
  await nextTick()
  return expanded.value
 }
 watch(disabled,v=>{if(v)hide()})
 onBeforeUnmount(blur)
 return {button,panel,host,expanded,position,show,hide}
}
