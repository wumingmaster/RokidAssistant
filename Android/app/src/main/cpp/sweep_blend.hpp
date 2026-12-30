#pragma once
#include <opencv2/core.hpp>
#include <opencv2/imgproc.hpp>
#include <opencv2/stitching/detail/blenders.hpp>
#include <opencv2/stitching/detail/warpers.hpp>
#include <algorithm>
#include <cmath>
#include <numeric>
#include <vector>

namespace leqi::blend {
using namespace cv;

// Baked-in white lettering stays at the same pixels even as the view moves.
// Test the usual title strip in all four orientations, including rotated sweeps.
static Mat usable(const std::vector<Mat>& images) {
    Mat low, high;
    for (const Mat& im:images) {
        Mat gray;
        cvtColor(im,gray,COLOR_BGR2GRAY);
        if(low.empty()) { low=gray.clone(); high=gray.clone(); }
        else { cv::min(low,gray,low); cv::max(high,gray,high); }
    }
    Mat mask(low.size(),CV_8U,Scalar(255));
    for(int i=0;i<4;i++) {
        int w=low.cols,h=low.rows;
        Rect area(w/50,h*91/100,w*32/100,h*8/100);
        Mat ink,base;
        // Contrast must be present against even the brightest nearby background.
        int r=std::max(3,std::min(w,h)/125);
        erode(high(area),base,getStructuringElement(MORPH_RECT,Size(2*r+1,2*r+1)));
        bitwise_and(low(area)>198,low(area)-base>44,ink);
        std::vector<Point> points;
        findNonZero(ink,points);
        if(points.size()>area.area()*.008) {
            Rect letters=boundingRect(points);
            if(letters.width>w*.095 && letters.height<h*.066) {
                int pad=std::max(4,r);
                Rect invalid(letters.x+area.x-pad,letters.y+area.y-pad,
                             letters.width+2*pad,letters.height+2*pad);
                mask(invalid & Rect(0,0,w,h)).setTo(0);
            }
        }
        rotate(low,low,ROTATE_90_CLOCKWISE);
        rotate(high,high,ROTATE_90_CLOCKWISE);
        rotate(mask,mask,ROTATE_90_CLOCKWISE);
    }
    return mask;
}

struct Layer {
    Mat image,valid;
    Rect bounds;
    float center;
};

// Choose a single continuous path through the overlap. In particular, don't
// stitch little islands from different instants into ripples or moving clouds.
static void join(Layer& left,Layer& right) {
    Rect common=left.bounds & right.bounds;
    if(common.width<8 || common.height<8) return;
    Rect a=common-left.bounds.tl(),b=common-right.bounds.tl();
    Mat x=left.image(a), y=right.image(b), vx=left.valid(a),vy=right.valid(b);
    Mat diff,dx,dy,edge,other;
    absdiff(x,y,diff);
    cvtColor(diff,diff,COLOR_BGR2GRAY);
    cvtColor(x,dx,COLOR_BGR2GRAY);
    cvtColor(y,dy,COLOR_BGR2GRAY);
    morphologyEx(dx,edge,MORPH_GRADIENT,Mat());
    morphologyEx(dy,other,MORPH_GRADIENT,Mat());
    cv::max(edge,other,edge);
    GaussianBlur(edge,edge,Size(9,9),2.);
    // Also compare the local texture. Two grey pixels can match perfectly while
    // the wave crests behind them have completely different contrast.
    Mat texture,avg,delta;
    absdiff(dx,dy,delta);
    boxFilter(delta,texture,-1,Size(13,13));
    GaussianBlur(diff,avg,Size(3,3),.75);
    addWeighted(avg,.72,texture,.28,0,diff);
    const int w=common.width,h=common.height;
    float mid=.5f*(left.center+right.center)-common.x;
    std::vector<float> prev(w),next(w);
    Mat parent(h,w,CV_8S);
    for(int j=0;j<h;j++){
        const uchar *u=vx.ptr(j),*v=vy.ptr(j),*d=diff.ptr(j),*g=edge.ptr(j);
        auto* from=parent.ptr<signed char>(j);
        for(int i=0;i<w;i++){
            int k=i;
            if(i>0 && prev[i-1]+2<prev[k]) k=i-1;
            if(i+1<w && prev[i+1]+2<prev[k]) k=i+1;
            float distance=(i-mid)/w;
            float mismatch=u[i]&&v[i]?std::min(80.f,d[i]+.28f*g[i]):90.f;
            next[i]=prev[k]+(i==k?0:2)+mismatch+100*distance*distance;
            from[i]=static_cast<signed char>(k-i);
        }
        prev.swap(next);
    }
    int k=int(std::min_element(prev.begin(),prev.end())-prev.begin());
    int feather=std::clamp(w/12,6,42);
    for(int j=h-1;j>=0;j--){
        uchar *u=vx.ptr(j),*v=vy.ptr(j);
        // Crossfade small waves and exposure drift, but do not average
        // foreground objects with the sky when parallax separates them.
        int spread=feather;
        for(int r=0;r<=feather && r<=k && k+r<w;r++){
            if(diff.at<uchar>(j,k-r)>50 || diff.at<uchar>(j,k+r)>50 ||
               edge.at<uchar>(j,k-r)>86 || edge.at<uchar>(j,k+r)>86) {
                spread=r;
                break;
            }
        }
        for(int i=0;i<w;i++)if(u[i]&&v[i]){
            if(i<k-spread) v[i]=0;
            else if(i>=k+spread) u[i]=0;
            else {
                float t=(i-k+spread+.5f)/(2*spread);
                v[i]=saturate_cast<uchar>(255*t*t*(3-2*t));
                u[i]=255-v[i];
            }
        }
        k+=parent.at<signed char>(j,k);
    }
}

// The low frequencies fade across a wide area. Keep fine texture on one side.
static void compose(const std::vector<Mat>& images,const std::vector<detail::CameraParams>& cams,
                    detail::SphericalWarper& warper, Rect roi, const Mat& usable,
                    Mat& output, Mat& covered) {
    std::vector<size_t> order(images.size());
    std::iota(order.begin(),order.end(),0);
    auto heading=[&](size_t i) {
        const Mat& r=cams[i].R;
        return std::atan2(r.at<float>(0,2),r.at<float>(2,2));
    };
    std::stable_sort(order.begin(),order.end(),[&](size_t a,size_t b){return heading(a)<heading(b);});
    detail::MultiBandBlender blender(false,7);
    blender.prepare(roi);
    Mat claimed=Mat::zeros(roi.size(),CV_8U);
    auto add=[&](const Layer& layer) {
        Mat signedImage;
        layer.image.convertTo(signedImage,CV_16S);
        blender.feed(signedImage,layer.valid,layer.bounds.tl());
        claimed(layer.bounds-roi.tl()).setTo(255,layer.valid);
    };
    Layer previous;
    for(auto i:order) {
        Mat k,mapX,mapY;
        cams[i].K().convertTo(k,CV_32F);
        Layer layer;
        Point origin=warper.buildMaps(images[i].size(),k,cams[i].R,mapX,mapY).tl();
        layer.bounds=Rect(origin,mapX.size());
        if((layer.bounds & roi)!=layer.bounds)throw std::runtime_error("warp outside panorama");
        layer.center=warper.warpPoint(Point2f(images[i].cols*.5f,images[i].rows*.5f),k,cams[i].R).x;
        remap(images[i],layer.image,mapX,mapY,INTER_LINEAR,BORDER_REFLECT);
        remap(usable,layer.valid,mapX,mapY,INTER_NEAREST,BORDER_CONSTANT);
        // A third frame may overlap an already blended pair. Do not let it
        // reopen old seams or ghost a moving object far away from this join.
        layer.valid.setTo(0,claimed(layer.bounds-roi.tl()));
        if(!previous.image.empty()){
            join(previous,layer);
            add(previous);
        }
        previous=std::move(layer);
    }
    add(previous);
    Mat mixed;
    blender.blend(mixed,covered);
    mixed.convertTo(output,CV_8U);
}
}
