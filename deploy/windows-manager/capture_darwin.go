//go:build previewcapture && darwin

package main

/*
#cgo CFLAGS: -x objective-c -fblocks
#cgo LDFLAGS: -framework Cocoa -framework WebKit
#import <Cocoa/Cocoa.h>
#import <WebKit/WebKit.h>
static WKWebView *web(NSView *v) {
 if ([v isKindOfClass:WKWebView.class]) return (WKWebView *)v;
 for (NSView *c in v.subviews) {WKWebView *w=web(c); if (w) return w;}
 return nil;
}
static void saveView(WKWebView *w, NSString *path,int index) {
 NSString *name=@[@"overview",@"config",@"help",@"edit",@"changes",@"review",@"accept",@"history",@"event",@"sanitized",@"recovery",@"incident",@"tasks",@"archives",@"preflight",@"report",@"diagnostics",@"upgrade"][index];
 [w takeSnapshotWithConfiguration:nil completionHandler:^(NSImage *img, NSError *error){
  if(!img){fprintf(stderr,"snapshot failed\n");exit(31);}
  NSBitmapImageRep *rep=[NSBitmapImageRep imageRepWithData:img.TIFFRepresentation];
  NSData *png=[rep representationUsingType:NSBitmapImageFileTypePNG properties:@{}];
  if(![png writeToFile:[path stringByAppendingPathComponent:[name stringByAppendingString:@".png"]] atomically:YES])exit(32);
  if(index==17)exit(0);
  NSString *cmd=@[
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='configuration';s.dispatchEvent(new Event('change'));})()",
    @"(()=>{document.querySelector('.cfg .view').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close').click();document.querySelector('tr[data-key=\"app.status.retention-days\"] .edit').click();setTimeout(()=>{const i=document.querySelector('dialog[open] input.entry');i.value='120';i.dispatchEvent(new Event('input'))},300)})()",
    @"(()=>{document.querySelector('dialog[open] .primary').click();setTimeout(()=>document.querySelector('.heading .primary').click(),320)})()",
    @"(()=>{document.querySelector('dialog[open] .close').click();document.querySelector('.tools button').click();document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='verifyConfig';s.dispatchEvent(new Event('change'));})()",
    @"(()=>{document.querySelector('.audit button').click();setTimeout(()=>document.querySelector('dialog[open] input').click(),130)})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='handover';s.dispatchEvent(new Event('change'));})()",
    @"(()=>{document.querySelectorAll('.log tbody button')[1].click()})()",
    @"(()=>{document.querySelector('dialog[open] .primary').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='recovery';s.dispatchEvent(new Event('change'));setTimeout(()=>document.querySelector('.backup-list button')?.click(),150)})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='single';s.dispatchEvent(new Event('change'));})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='busy';s.dispatchEvent(new Event('change'));setTimeout(()=>{document.querySelector('nav button[data-page=tasks]').click();setTimeout(()=>document.querySelector('.probe').click(),80)},80)})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='dbdemo';s.dispatchEvent(new Event('change'));})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='conflict';s.dispatchEvent(new Event('change'));})()",
    @"(()=>{document.querySelector('.diagnostics .primary')?.click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='fault';s.dispatchEvent(new Event('change'));})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='upgrade';s.dispatchEvent(new Event('change'));})()"
  ][index];
  [w evaluateJavaScript:cmd completionHandler:^(id res,NSError *err){
   if(err){fprintf(stderr,"snapshot action %d failed\n",index);exit(35);}
   dispatch_after(dispatch_time(DISPATCH_TIME_NOW,950*NSEC_PER_MSEC),dispatch_get_main_queue(),^{saveView(w,path,index+1);});
  }];
 }];
}
static void ownWindow(const char *outPath){
 NSString *path=[[NSString alloc]initWithUTF8String:outPath];
 dispatch_async(dispatch_get_main_queue(),^{
  for (NSWindow *window in NSApp.windows){
   WKWebView *w=web(window.contentView);
   if(w){
    [w evaluateJavaScript:@"[document.documentElement.dataset.ready, document.querySelector('h1')?.innerText || document.body.innerText.slice(0,60)].join('/')" completionHandler:^(id res,NSError *err){fprintf(stderr,"MRR View: %s\n",[[res description]UTF8String]);saveView(w,path,0);}];
    return;
   }
  }
  exit(33);
 });
}
*/
import "C"
import (
	"os"
	"time"
)

func init() {
	if path := os.Getenv("MRR_TEST_CAPTURE"); path != "" {
		go func() {
			time.Sleep(3 * time.Second)
			C.ownWindow(C.CString(path))
			time.Sleep(50 * time.Second)
			os.Exit(34)
		}()
	}
}
