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
 NSString *name=@[@"run",@"trouble",@"health",@"backup",@"time",@"check",@"confirm",@"result",@"settings",@"finder"][index];
 [w takeSnapshotWithConfiguration:nil completionHandler:^(NSImage *img, NSError *error){
  if(!img){fprintf(stderr,"snapshot failed\n");exit(31);}
  NSBitmapImageRep *rep=[NSBitmapImageRep imageRepWithData:img.TIFFRepresentation];
  NSData *png=[rep representationUsingType:NSBitmapImageFileTypePNG properties:@{}];
  if(![png writeToFile:[path stringByAppendingPathComponent:[name stringByAppendingString:@".png"]] atomically:YES])exit(32);
  if(index==9)exit(0);
  NSString *cmd=@[
    @"document.querySelector('nav [data-page=trouble]').click()",
    @"document.querySelector('[data-to=health]').click()",
    @"document.querySelector('nav [data-page=protect]').click()",
    @"(()=>{document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=lost]').click(),100)})()",
    @"document.querySelector('.restoreFlow .foot .primary').click()",
    @"document.querySelector('.restoreFlow .foot .primary').click()",
    @"document.querySelector('.restoreFlow dialog .primary').click()",
    @"document.querySelector('nav [data-page=settings]').click()",
    @"document.querySelector('.findTask').click()"
  ][index];
  [w evaluateJavaScript:cmd completionHandler:^(id res,NSError *err){
   if(err){fprintf(stderr,"snapshot action %d failed\n",index);exit(35);}
   dispatch_after(dispatch_time(DISPATCH_TIME_NOW,(index==6?2200:780)*NSEC_PER_MSEC),dispatch_get_main_queue(),^{saveView(w,path,index+1);});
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
			time.Sleep(85 * time.Second)
			os.Exit(34)
		}()
	}
}
