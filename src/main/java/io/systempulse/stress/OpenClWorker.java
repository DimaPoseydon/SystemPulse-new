package io.systempulse.stress;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import io.systempulse.security.Windows;
import java.util.ArrayList;
import java.util.List;

public final class OpenClWorker {
  private static final int COUNT = 65536;

  private OpenClWorker() {}

  private static void ok(int code) {
    if (code != 0) {
      throw new IllegalStateException("OpenCL " + code);
    }
  }

  public static void main(String[] args) throws Exception {
    if (Native.POINTER_SIZE == 8 && System.in.read() == 1) {
      OpenClWorker.Cl api =
          Native.load(
              Windows.HOST ? Windows.system().resolve("OpenCL.dll").toString() : "libOpenCL.so.1",
              OpenClWorker.Cl.class);
      Pointer[] platforms = new Pointer[16];
      int[] count = new int[] {0};
      ok(api.clGetPlatformIDs(platforms.length, platforms, count));
      if (count[0] <= platforms.length) {
        List<Pointer> devices = new ArrayList<>();

        for (Pointer platform : platforms) {
          if (platform != null) {
            Pointer[] gpu = new Pointer[2];
            int rc = api.clGetDeviceIDs(platform, 4L, 2, gpu, count);
            if (rc != -1) {
              ok(rc);
              if (count[0] != 1) {
                return;
              }

              devices.add(gpu[0]);
            }
          }
        }

        if (devices.size() == 1) {
          Pointer[] ids = new Pointer[] {devices.getFirst()};
          int[] err = new int[] {0};
          Pointer context = api.clCreateContext(null, 1, ids, null, null, err);
          ok(err[0]);
          Pointer queue = api.clCreateCommandQueueWithProperties(context, ids[0], null, err);
          ok(err[0]);
          String src =
              "__kernel void pulse(__global uint *out) {\n"
                  + "  uint id=get_global_id(0), v=id;\n"
                  + "  for(uint i=0;i<512;i++) v=rotate(v^i,7U)*1664525U+1013904223U;\n"
                  + "  out[id]=v;\n"
                  + "}\n";
          Pointer program =
              api.clCreateProgramWithSource(context, 1, new String[] {src}, null, err);
          ok(err[0]);
          ok(api.clBuildProgram(program, 1, ids, null, null, null));
          Pointer kernel = api.clCreateKernel(program, "pulse", err);
          ok(err[0]);
          Pointer buffer = api.clCreateBuffer(context, 2L, 262144L, null, err);
          ok(err[0]);

          try (Memory arg = new Memory(8L);
              Memory result = new Memory(4L); ) {
            arg.setPointer(0L, buffer);
            ok(api.clSetKernelArg(kernel, 0, 8L, arg));
            int index = 0;

            do {
              ok(
                  api.clEnqueueNDRangeKernel(
                      queue, kernel, 1, null, new long[] {65536L}, null, 0, null, null));
              ok(api.clEnqueueReadBuffer(queue, buffer, 1, index * 4L, 4L, result, 0, null, null));
              int expected = index;

              for (int i = 0; i < 512; i++) {
                expected = Integer.rotateLeft(expected ^ i, 7) * 1664525 + 1013904223;
              }

              if (result.getInt(0L) != expected) {
                System.out.write(2);
                System.out.flush();
                return;
              }

              index = (index + 7919) % 65536;
              System.out.write(1);
              System.out.flush();
            } while (System.in.read() == 1);
          } finally {
            api.clReleaseMemObject(buffer);
            api.clReleaseKernel(kernel);
            api.clReleaseProgram(program);
            api.clReleaseCommandQueue(queue);
            api.clReleaseContext(context);
          }
        }
      }
    }
  }

  private interface Cl extends Library {
    int clGetPlatformIDs(int n, Pointer[] platforms, int[] found);

    int clGetDeviceIDs(Pointer platform, long type, int n, Pointer[] devices, int[] found);

    Pointer clCreateContext(
        Pointer properties, int n, Pointer[] devices, Pointer cb, Pointer data, int[] error);

    Pointer clCreateCommandQueueWithProperties(
        Pointer context, Pointer device, Pointer props, int[] error);

    Pointer clCreateProgramWithSource(
        Pointer context, int n, String[] strings, Pointer lengths, int[] error);

    int clBuildProgram(
        Pointer program, int n, Pointer[] devices, String flags, Pointer cb, Pointer data);

    Pointer clCreateKernel(Pointer program, String name, int[] error);

    Pointer clCreateBuffer(Pointer context, long flags, long size, Pointer host, int[] error);

    int clSetKernelArg(Pointer kernel, int index, long size, Pointer value);

    int clEnqueueNDRangeKernel(
        Pointer queue,
        Pointer kernel,
        int dims,
        Pointer offsets,
        long[] global,
        Pointer local,
        int n,
        Pointer list,
        Pointer event);

    int clEnqueueReadBuffer(
        Pointer queue,
        Pointer buf,
        int block,
        long offset,
        long size,
        Pointer out,
        int n,
        Pointer list,
        Pointer event);

    int clReleaseMemObject(Pointer buffer);

    int clReleaseKernel(Pointer kernel);

    int clReleaseProgram(Pointer program);

    int clReleaseCommandQueue(Pointer queue);

    int clReleaseContext(Pointer context);
  }
}
