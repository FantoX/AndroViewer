#include "ntuser.h"
#include "wine/unixlib.h"

enum androviewer_funcs
{
    unix_init,
    unix_funcs_count
};

struct init_params
{
    UINT64 people;      /* function that takes people_params */
};

struct people_params
{
    struct dispatch_callback_params dispatch;
    UINT window;        /* that shows the list */
    UINT leave;         /* whose connection to end, or 0 */
};
