package io.systempulse.stress;

import com.sun.jna.Pointer;
import io.systempulse.hardware.WinKernels;
import java.io.DataOutputStream;

public final class Direct3DWorker {
  private Direct3DWorker() {}

  public static void main(String[] args) throws Exception {
    if (System.in.read() == 1) {
      WinKernels.Api api = WinKernels.API;
      if (api != null) {
        if (args.length == 1) {
          Pointer gpu = api.openGpu(args[0]);
          if (gpu != null) {
            try {
              do {
                int status = api.checkGpu(gpu);
                if (status != 1) {
                  System.out.write(status == 0 ? 2 : 3);
                  if (status < 0) {
                    new DataOutputStream(System.out).writeInt(status);
                  }

                  System.out.flush();
                  return;
                }

                System.out.write(1);
                System.out.flush();
              } while (System.in.read() == 1);
            } finally {
              api.closeGpu(gpu);
            }
          }
        }
      }
    }
  }
}
