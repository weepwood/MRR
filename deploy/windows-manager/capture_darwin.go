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
 NSString *name=@[@"overview",@"config",@"install",@"preflight",@"report",@"diagnostics"][index];
 [w takeSnapshotWithConfiguration:nil completionHandler:^(NSImage *img, NSError *error){
  if(!img){fprintf(stderr,"snapshot failed\n");exit(31);}
  NSBitmapImageRep *rep=[NSBitmapImageRep imageRepWithData:img.TIFFRepresentation];
  NSData *png=[rep representationUsingType:NSBitmapImageFileTypePNG properties:@{}];
  if(![png writeToFile:[path stringByAppendingPathComponent:[name stringByAppendingString:@".png"]] atomically:YES])exit(32);
  if(index==5)exit(0);
  NSString *cmd=index==0?@"document.querySelectorAll('nav button')[1].click();setTimeout(()=>document.querySelector('.heading .primary')?.click(),80)" : @"const s=document.querySelector('#scene');s.value='fresh';s.dispatchEvent(new Event('change'));setTimeout(()=>document.querySelector('.picker button:last-child')?.click(),80);setTimeout(()=>document.querySelector('.bottom .primary')?.click(),180)";
  if(index==2)cmd=@"(()=>{const p=document.querySelector('#scene');p.value='conflict';p.dispatchEvent(new Event('change'))})()";
  if(index==3)cmd=@"document.querySelector('.diagnostics .primary')?.click()";
  if(index==4)cmd=@"(()=>{document.querySelector('dialog[open]')?.close();const p=document.querySelector('#scene');p.value='fault';p.dispatchEvent(new Event('change'))})()";
  [w evaluateJavaScript:cmd completionHandler:^(id res,NSError *err){
   dispatch_after(dispatch_time(DISPATCH_TIME_NOW,800*NSEC_PER_MSEC),dispatch_get_main_queue(),^{saveView(w,path,index+1);});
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
			time.Sleep(12 * time.Second)
			os.Exit(34)
		}()
	}
}
